package io.github.mangi.eta.agent.device;

interface IPrivilegedShellCallback {
    void onOutput(int stream, in byte[] data, int length) = 0;

    void onComplete(int exitCode, boolean timedOut, boolean truncated) = 1;
}
