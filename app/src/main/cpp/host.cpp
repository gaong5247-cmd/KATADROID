#include "engine.h"

#include <iostream>
#ifdef USE_ONNX_BACKEND
#include <fstream>
#include "neuralnet/onnxmodelbuilder.h"
#endif

int main(int argc, char** argv) {
    try {
#ifdef USE_ONNX_BACKEND
        if (argc == 4 && std::string(argv[1]) == "dumponnx") {
            ModelDesc model;
            ModelDesc::loadFromFileMaybeGZipped(argv[2], model, "");
            OnnxModelBuilder::BuildParams params;
            params.nnXLen = 19;
            params.nnYLen = 19;
            params.transformerNHWC = true;
            params.scale8Applied = model.applyScale8ToReduceActivations();
            auto result = OnnxModelBuilder::build(model, params, nullptr);
            std::ofstream output(argv[3], std::ios::binary);
            output.write(result.serializedModel.data(), result.serializedModel.size());
            return output ? 0 : 1;
        }
#endif
        MobileEngine engine(argc > 1 ? argv[1] : "", ".", 2, "mobile-test");
        std::string line;
        while (std::getline(std::cin, line)) {
            try {
                std::cout << engine.command(line) << std::endl;
            } catch (const std::exception& error) {
                std::cerr << error.what() << std::endl;
                return 2;
            }
        }
    } catch (const std::exception& error) {
        std::cerr << error.what() << std::endl;
        return 1;
    }
}
