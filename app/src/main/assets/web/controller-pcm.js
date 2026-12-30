'use strict';

// The browser mixes input to mono. Prefer an AudioContext at 16 kHz, but also
// handle native rates such as 44.1/48 kHz without rounding each render quantum.
class PocketPcm extends AudioWorkletProcessor {
  constructor() {
    super();
    this.batch = new DataView(new ArrayBuffer(4 * 320 * 2));
    this.samples = 0;
    this.phase = this.sum = this.peak = 0;
    this.done = false;
    this.port.onmessage = event => {
      if (event.data !== 'finish' || this.done) return;
      this.done = true;
      if (this.samples) this.flush();
      this.port.postMessage({finished:true});
    };
  }
  flush() {
    const bytes = Math.ceil(this.samples / 320) * 640;
    const data = bytes === this.batch.byteLength ? this.batch.buffer : this.batch.buffer.slice(0,bytes);
    this.port.postMessage({data,peak:this.peak,time:currentTime}, [data]);
    this.batch = new DataView(new ArrayBuffer(4 * 320 * 2));
    this.samples = this.peak = 0;
  }
  process(inputs) {
    if (this.done) return false;
    const mono = inputs[0]?.[0];
    if (!mono) return true;
    for (const input of mono) {
      let left = 16000;
      while (left > 0) {
        const part = Math.min(left,sampleRate-this.phase);
        this.sum += input * part;
        this.phase += part;
        left -= part;
        if (this.phase === sampleRate) {
          const value = Math.max(-1,Math.min(1,this.sum / sampleRate));
          this.peak = Math.max(this.peak,Math.abs(value));
          this.batch.setInt16(this.samples++ * 2, Math.round(value < 0 ? value * 32768 : value * 32767), true);
          this.phase = this.sum = 0;
          if (this.samples === 1280) this.flush();
        }
      }
    }
    // Leave the output silent. No local monitoring of the microphone.
    return true;
  }
}
registerProcessor('pocket-pcm',PocketPcm);
