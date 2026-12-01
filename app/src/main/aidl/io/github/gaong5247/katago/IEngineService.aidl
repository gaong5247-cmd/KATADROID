package io.github.gaong5247.katago;

interface IEngineService {
    long open(String backend, String path, long seed);
    String execute(long handle, String request);
    oneway void cancel(long handle, long generation);
    void release(long handle);
    oneway void releaseAsync(long handle);
    long[] stats();
}
