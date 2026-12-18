#include "engine.h"

#include "dataio/sgf.h"
#include "program/setup.h"
#ifdef USE_OPENCL_BACKEND
#include "neuralnet/openclhelpers.h"
#endif

#include <algorithm>
#include <chrono>
#include <cmath>
#include <mutex>
#include <sstream>
#include <stdexcept>

namespace {
using Json = nlohmann::json;
using Clock = std::chrono::steady_clock;

int boardSize(int requested) {
    if (requested != 9 && requested != 13 && requested != 19)
        throw std::runtime_error("Supported board sizes are 9, 13 and 19");
    return requested;
}

Loc pointToLoc(int point, int size) {
    if (point == -1) return Board::PASS_LOC;
    if (point < 0 || point >= size * size) throw std::runtime_error("Point is outside the board");
    return Location::getLoc(point % size, point / size, size);
}

int locToPoint(Loc loc, int size) {
    if (loc == Board::PASS_LOC || loc == Board::NULL_LOC) return -1;
    return Location::getY(loc, size) * size + Location::getX(loc, size);
}

Json encodeMove(const Move& move, int size) {
    return Json::array({PlayerIO::playerToStringShort(move.pla), locToPoint(move.loc, size)});
}

Move decodeMove(const Json& move, int size) {
    return Move(pointToLoc(move.at(1).get<int>(), size),
                PlayerIO::parsePlayer(move.at(0).get<std::string>()));
}

Rules readRules(const Json& position) {
    const auto komi = position.value("komi", 6.5f);
    if (!Rules::komiIsIntOrHalfInt(komi) || komi < Rules::MIN_USER_KOMI || komi > Rules::MAX_USER_KOMI)
        throw std::runtime_error("Komi must be a whole or half number within ±400");
    return Rules::parseRulesWithoutKomi(position.value("rules", std::string("japanese")), komi);
}

Json newGame(const Json& request) {
    const int size = boardSize(request.value("size", 19));
    const int handicap = request.value("handicap", 0);
    if (handicap < 0 || handicap == 1 || handicap > 9)
        throw std::runtime_error("Handicap must be 0 or 2–9");
    const int low = size == 9 ? 2 : 3;
    const int high = size - 1 - low;
    const int center = size / 2;
    Json placements = Json::array();
    const auto black = [&](int x, int y) { placements.push_back(Json::array({"B", y * size + x})); };
    if (handicap >= 2) { black(high, low); black(low, high); }
    if (handicap >= 3) black(high, high);
    if (handicap >= 4) black(low, low);
    if (handicap >= 6) { black(low, center); black(high, center); }
    if (handicap >= 8) { black(center, low); black(center, high); }
    if (handicap == 5 || handicap == 7 || handicap == 9) black(center, center);
    return {{"size", size}, {"rules", request.value("rules", std::string("japanese"))},
            {"komi", request.value("komi", 6.5f)}, {"start", handicap == 0 ? "B" : "W"},
            {"handicap", handicap}, {"setup", placements}, {"moves", Json::array()}};
}

struct Game {
    int size;
    Board board;
    BoardHistory history;
    std::vector<int> numbers;

    Game(const Json& position, const BoardHistoryModes& modes)
        : size(boardSize(position.at("size").get<int>())), board(size, size), numbers(size * size, 0) {
        std::vector<Move> placements;
        for (const auto& item : position.at("setup")) {
            const auto move = decodeMove(item, size);
            if (move.loc == Board::PASS_LOC) throw std::runtime_error("Invalid setup stone");
            placements.push_back(move);
        }
        if (!board.setStonesFailIfNoLibs(placements))
            throw std::runtime_error("Setup contains a group without liberties");
        const auto initial = PlayerIO::parsePlayer(position.at("start").get<std::string>());
        history = BoardHistory(board, initial, readRules(position), 0, modes);
        history.overrideNumHandicapStones = position.value("handicap", 0);
        int turn = 0;
        for (const auto& item : position.at("moves")) {
            const auto move = decodeMove(item, size);
            if (!history.makeBoardMoveTolerant(board, move.loc, move.pla, false))
                throw std::runtime_error("The game record contains an illegal move");
            ++turn;
            for (int point = 0; point < size * size; ++point) {
                if (board.colors[pointToLoc(point, size)] == C_EMPTY) numbers[point] = 0;
            }
            const auto point = locToPoint(move.loc, size);
            if (point >= 0 && board.colors[move.loc] != C_EMPTY) numbers[point] = turn;
        }
        if (position.contains("resigned"))
            history.setWinnerByResignation(getOpp(PlayerIO::parsePlayer(position.at("resigned").get<std::string>())));
        if (position.value("scored", false)) {
            // Removing agreed dead stones records them as prisoners for territory scoring.
            for (const auto& item : position.value("dead", Json::array())) {
                const auto loc = pointToLoc(item.get<int>(), size);
                if (loc == Board::PASS_LOC || board.colors[loc] == C_EMPTY) continue;
                const auto color = board.colors[loc];
                board.setStone(loc, C_EMPTY);
                if (color == C_BLACK) ++board.numBlackCaptures;
                if (color == C_WHITE) ++board.numWhiteCaptures;
                numbers[locToPoint(loc, size)] = 0;
            }
            history.endAndScoreGameNow(board);
        }
    }

    Json view(const Json& position) const {
        std::vector<int> stones;
        stones.reserve(size * size);
        for (int point = 0; point < size * size; ++point)
            stones.push_back(board.colors[pointToLoc(point, size)]);
        Json result = {{"position", position}, {"stones", stones}, {"numbers", numbers},
                       {"next", PlayerIO::playerToStringShort(history.presumedNextMovePla)},
                       {"blackPrisoners", board.numWhiteCaptures}, {"whitePrisoners", board.numBlackCaptures},
                       {"encore", history.encorePhase}, {"finished", history.isGameFinished},
                       {"scored", history.isScored}, {"resignation", history.isResignation},
                       {"noResult", history.isNoResult}, {"whiteScore", history.finalWhiteMinusBlackScore}};
        result["winner"] = history.winner == C_EMPTY ? "" : PlayerIO::playerToStringShort(history.winner);
        return result;
    }
};

Json readSgf(const std::string& data) {
    auto sgf = Sgf::parse(data);
    const auto dimensions = sgf->getXYSize();
    const int size = boardSize(dimensions.x);
    if (dimensions.y != size) throw std::runtime_error("Only square SGF boards are supported");
    std::vector<Move> setup;
    std::vector<Move> moves;
    sgf->getPlacements(setup, size, size);
    sgf->getMoves(moves, size, size);
    Rules rules = sgf->hasRules() ? sgf->getRulesOrFail() : Rules::parseRules("japanese");
    Json position = {{"size", size}, {"rules", rules.toStringNoKomi()},
                     {"komi", sgf->getKomiOrDefault(rules.komi)}, {"handicap", sgf->getHandicapValue()},
                     {"start", PlayerIO::playerToStringShort(sgf->getFirstPlayerColor())},
                     {"setup", Json::array()}, {"moves", Json::array()}};
    for (const auto& move : setup) position["setup"].push_back(encodeMove(move, size));
    for (const auto& move : moves) position["moves"].push_back(encodeMove(move, size));
    return position;
}

bool isPrefix(const Json& previous, const Json& next) {
    if (previous.is_null() || previous.at("moves").size() > next.at("moves").size()) return false;
    for (const auto* key : {"size", "komi", "rules", "start", "setup", "handicap"})
        if (previous.value(key, Json()) != next.value(key, Json())) return false;
    return std::equal(previous.at("moves").begin(), previous.at("moves").end(), next.at("moves").begin());
}

void initializeGlobals() {
    static std::once_flag flag;
    std::call_once(flag, [] {
        Board::initHash();
        ScoreValue::initTables();
        ConfigParser config;
        Setup::initializeSession(config);
    });
}
}  // namespace

struct MobileEngine::Impl {
    Logger logger;
    std::unique_ptr<NNEvaluator> evaluator;
    std::unique_ptr<Search> search;
    std::unique_ptr<Search> secondSearch;
    std::string actualBackend;
    std::string deviceName;
    Json lastPosition;
    Json secondPosition;
    std::string seed;
    BoardHistoryModes modes;

    Impl(const std::string& model, const std::string& cache, int threads,
         const std::string& seedValue, const std::string& provider, const std::string& runtime) : seed(seedValue) {
        initializeGlobals();
        if (model.empty()) return;
        std::map<std::string, std::string> options{
            {"numSearchThreads", std::to_string(threads)}, {"nnCacheSizePowerOfTwo", "12"},
            {"nnMutexPoolSizePowerOfTwo", "9"}, {"homeDataDir", cache}
        };
#ifdef USE_OPENCL_BACKEND
        logger.addFile(cache + "/startup.log");
        options["numNNServerThreadsPerModel"] = "1";
        options["nnCacheSizePowerOfTwo"] = "10";
#ifdef KATAGO_CLVK
        setenv("CLVK_CACHE_DIR", cache.c_str(), 1);
        setenv("CLVK_LOG", "2", 1);
        setenv("CLVK_LOG_DEST", ("file:" + cache + "/clvk.log").c_str(), 1);
#endif
        setenv("KATAGO_MOBILE_GPU_LOG", (cache + "/startup.log").c_str(), 1);
        logger.write("Enumerating OpenCL GPU devices");
        const auto devices = DeviceInfo::getAllDeviceInfosOnSystem(&logger);
        auto gpu = std::find_if(devices.begin(), devices.end(), [](const auto& device) {
            return (device.deviceType & CL_DEVICE_TYPE_GPU) != 0;
        });
        if (gpu == devices.end()) throw std::runtime_error("No OpenCL GPU is exposed to the app");
        options["openclDeviceToUse"] = std::to_string(gpu->gpuIdx);
        options["openclUseFP16"] = "false";
        options["openclMobileSafe"] = "true";
        const int maxBatch = 1;
#ifdef KATAGO_CLVK
        actualBackend = "Vulkan GPU (clvk)";
#else
        actualBackend = "OpenCL GPU (system)";
#endif
        deviceName = gpu->name;
        logger.write("GPU selected: " + actualBackend + " / " + deviceName);
        logger.write("Preparing mobile 8x8 FP32 kernels and loading model");
#elif defined(USE_ONNX_BACKEND)
        const bool qnn = provider == "qnn";
        options["onnxProvider"] = qnn ? "qnn" : "cpu";
        options["onnxQnnRuntimeDir"] = runtime;
        options["onnxPadBatch"] = qnn ? "true" : "false";
        if(qnn) options["onnxQnnProfileFile"] = cache + "/qnn-profile.csv";
        const int maxBatch = qnn ? 1 : 4;
        actualBackend = qnn ? "Qualcomm QNN HTP" : "ONNX Runtime CPU";
        deviceName = qnn ? "Qualcomm Hexagon" : "ONNX Runtime";
#else
        // Each Eigen worker can hold its own transformed weights. Limit duplication on mobile.
        options["numEigenThreadsPerModel"] = "1";
        const int maxBatch = 2;
        actualBackend = "CPU Eigen FP32";
        deviceName = "Eigen";
#endif
        ConfigParser config(options);
        Rand random(seed);
        const auto params = Setup::loadSingleParams(config, Setup::SETUP_FOR_ANALYSIS);
        evaluator.reset(Setup::initializeNNEvaluator(model, model, "", config, logger, random, threads,
            19, 19, Setup::MaxBatchSizeRequest::explicitSize(maxBatch), false, false, Setup::SETUP_FOR_BENCHMARKNN));
        evaluator->spawnServerThreads();
        bool verifyInference = (provider == "qnn");
#ifdef USE_OPENCL_BACKEND
        logger.write("Running first real GPU inference");
        verifyInference = true;
#endif
        if (verifyInference) {
            Board board(19, 19);
            BoardHistory history(board, P_BLACK, Rules::parseRules("chinese"), 0, BoardHistoryModes());
            NNResultBuf result;
            MiscNNInputParams options;
            evaluator->evaluate(board, history, P_BLACK, nullptr, options, result, true, true);
            if (!result.result || !std::isfinite(result.result->whiteWinProb) ||
                !std::isfinite(result.result->whiteScoreMean))
                throw std::runtime_error("Initial neural inference returned invalid results");
#ifdef USE_OPENCL_BACKEND
            logger.write("GPU inference verified");
#endif
        }
        if (evaluator->requiresSGFMetadata()) throw std::runtime_error("Human SL models require extra SGF metadata");
        search = std::make_unique<Search>(params, evaluator.get(), &logger, seed);
        modes = Search::resolveHistoryModes(params, evaluator.get());
    }

    Search& positionSearch(const Json& position, const Game& game, bool secondary) {
        if (secondary && !secondSearch)
            secondSearch = std::make_unique<Search>(search->searchParams, evaluator.get(), &logger, seed + "-white");
        auto& current = secondary ? *secondSearch : *search;
        auto& lastPosition = secondary ? secondPosition : this->lastPosition;
        bool supported = false;
        evaluator->getSupportedRules(game.history.rules, supported);
        if (!supported) throw std::runtime_error("This model does not support the selected rules");
        bool canReuse = isPrefix(lastPosition, position);
        if (canReuse) {
            const auto& moves = position.at("moves");
            for (size_t i = lastPosition.at("moves").size(); i < moves.size(); ++i) {
                const auto move = decodeMove(moves[i], game.size);
                if (current.getRootPla() != move.pla || !current.makeMove(move.loc, move.pla, false)) {
                    canReuse = false;
                    break;
                }
            }
        }
        if (!canReuse) current.setPosition(game.history.presumedNextMovePla, game.board, game.history);
        lastPosition = position;
        return current;
    }
};

MobileEngine::MobileEngine(const std::string& model, const std::string& cache, int threads,
                           const std::string& seed, const std::string& provider, const std::string& runtime)
    : impl(std::make_unique<Impl>(model, cache, std::clamp(threads, 1, 8), seed, provider, runtime)) {}

MobileEngine::~MobileEngine() = default;

void MobileEngine::cancel(std::int64_t generation) {
    auto cancelled = cancelledThrough.load();
    while (generation > cancelled && !cancelledThrough.compare_exchange_weak(cancelled, generation)) {}
}

std::string MobileEngine::command(const std::string& input) {
    auto request = Json::parse(input);
    const auto action = request.at("action").get<std::string>();
    if (action == "info") {
        Json info = {{"backend", impl->actualBackend}, {"device", impl->deviceName}};
        if (impl->evaluator) {
            info["name"] = impl->evaluator->getInternalModelName();
            info["fp16"] = impl->evaluator->getUsingFP16Mode().toString();
            info["version"] = impl->evaluator->getModelVersion();
            info["parameters"] = impl->evaluator->getNumModelParameters();
        }
        return info.dump();
    }
    if (action == "clearCache") {
        if (impl->evaluator) impl->evaluator->clearCache();
        if (impl->search) impl->search->clearSearch();
        if (impl->secondSearch) impl->secondSearch->clearSearch();
        return "{}";
    }
    Json position = action == "new" ? newGame(request) :
                    action == "loadSgf" ? readSgf(request.at("sgf")) : request.at("position");
    auto game = Game(position, impl->modes);

    if (action == "raw") {
        if (!impl->evaluator) throw std::runtime_error("Please load a compatible neural model");
        NNResultBuf result;
        MiscNNInputParams inputs;
        inputs.symmetry = 0;
        const auto start = Clock::now();
        impl->evaluator->evaluate(game.board, game.history, game.history.presumedNextMovePla,
                                  inputs, result, true, true);
        const double elapsed = std::chrono::duration<double>(Clock::now() - start).count();
        const auto& output = *result.result;
        std::vector<float> policy, ownership;
        for (int point = 0; point < game.size * game.size; ++point) {
            const auto index = output.getPos(pointToLoc(point, game.size), game.board);
            policy.push_back(output.policyProbs[index]);
            ownership.push_back(output.whiteOwnerMap[index]);
        }
        policy.push_back(output.policyProbs[output.getPos(Board::PASS_LOC, game.board)]);
        return Json({
            {"policy", policy}, {"ownership", ownership},
            {"value", {output.whiteWinProb, output.whiteLossProb, output.whiteNoResultProb}},
            {"score", {output.whiteScoreMean, output.whiteLead}}, {"inferenceSeconds", elapsed}
        }).dump();
    }
    if (action == "analyze") {
        if (!impl->search) throw std::runtime_error("Please load a compatible neural model");
        if (game.history.isGameFinished) throw std::runtime_error("The game is finished");
        const auto generation = request.value("generation", static_cast<std::int64_t>(0));
        const std::function<bool()> check = [&, generation] { return cancelledThrough.load() >= generation; };
        auto shouldStop = check;
        if (shouldStop()) return R"({"cancelled":true})";
        auto& search = impl->positionSearch(position, game, request.value("secondary", false));
        const bool ownership = request.value("ownership", false);
        if (search.alwaysIncludeOwnerMap != ownership) search.setAlwaysIncludeOwnerMap(ownership);
        auto params = search.searchParams;
        params.numThreads = std::clamp(request.value("threads", params.numThreads), 1, 8);
        const auto previousVisits = search.getRootVisits();
        params.maxVisits = request.value("fresh", false) ?
            previousVisits + std::clamp(request.value("visits", 32), 1, 1000000) :
            std::clamp(request.value("visits", 32), 1, 1000000);
        params.maxPlayouts = params.maxVisits;
        params.maxTime = std::clamp(request.value("seconds", 1.0), 0.05, 900.0);
        search.setParamsNoClearing(params);
        const auto started = Clock::now();
        const auto previousRows = impl->evaluator->numRowsProcessed();
        search.runWholeSearch(game.history.presumedNextMovePla, &shouldStop);
        if (shouldStop()) return R"({"cancelled":true})";
        const double elapsed = std::chrono::duration<double>(Clock::now() - started).count();
        Json result = {{"id", generation}, {"turnNumber", position.at("moves").size()},
                       {"elapsedSeconds", elapsed}, {"backend", impl->actualBackend}};
        if (!search.getAnalysisJson(P_WHITE, 16, false, true, ownership,
                                    false, false, false, true, false, result))
            throw std::runtime_error("Search did not produce an evaluation");
        result["visitsPerSecond"] = std::max<int64_t>(0, search.getRootVisits() - previousVisits) / elapsed;
        result["evaluationsPerSecond"] = (impl->evaluator->numRowsProcessed() - previousRows) / elapsed;
        result["newEvaluations"] = impl->evaluator->numRowsProcessed() - previousRows;
        result["chosen"] = locToPoint(search.getChosenMoveLoc(), game.size);
        return result.dump();
    }

    if (action == "saveSgf") {
        std::ostringstream output;
        WriteSgf::writeSgf(output, request.value("black", std::string("Black")),
                           request.value("white", std::string("White")), game.history, {});
        return Json({{"sgf", output.str()}}).dump();
    }
    if (action == "play") {
        const auto point = request.at("point").get<int>();
        const auto loc = pointToLoc(point, game.size);
        const auto next = game.history.presumedNextMovePla;
        if (game.history.isGameFinished || !game.history.isLegal(game.board, loc, next))
            throw std::runtime_error("That move is illegal");
        position["moves"].push_back(encodeMove(Move(loc, next), game.size));
    } else if (action == "undo") {
        if (position.contains("resigned") || position.contains("scored")) {
            position.erase("resigned");
            position.erase("scored");
            position.erase("dead");
        } else if (!position["moves"].empty()) {
            const auto turn = position["moves"].size() - 1;
            position["moves"].erase(turn);
        }
    } else if (action == "resign") {
        if (game.history.isGameFinished) throw std::runtime_error("The game is finished");
        position["resigned"] = PlayerIO::playerToStringShort(game.history.presumedNextMovePla);
    } else if (action == "score") {
        if (game.history.isResignation) throw std::runtime_error("The game ended by resignation");
        position["scored"] = true;
        position["dead"] = request.value("dead", Json::array());
    } else if (action != "new" && action != "show" && action != "loadSgf") {
        throw std::runtime_error("Unknown engine command");
    }
    return Game(position, impl->modes).view(position).dump();
}
