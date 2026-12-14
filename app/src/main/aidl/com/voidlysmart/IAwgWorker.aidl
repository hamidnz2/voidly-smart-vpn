package com.voidlysmart;

interface IAwgWorker {
    boolean startTunnel(in byte[] config);
    long[] sample();
    boolean closeTunnel();
    int workerPid();
}
