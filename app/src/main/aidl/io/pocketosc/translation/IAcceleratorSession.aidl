package io.pocketosc.translation;

interface IAcceleratorSession {
    String device();
    boolean begin(in byte[] start, in byte[] prompt, in byte[] end);
    boolean audio(in byte[] samples);
    @nullable byte[] next();
    boolean ready();
    void release();
}
