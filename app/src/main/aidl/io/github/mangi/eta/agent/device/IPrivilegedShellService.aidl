package io.github.mangi.eta.agent.device;

interface IPrivilegedShellService {
    int identity();

    void execute(
        String command,
        in byte[] input,
        long timeoutMillis,
        int maxOutputBytes,
        io.github.mangi.eta.agent.device.IPrivilegedShellCallback callback
    );
}
