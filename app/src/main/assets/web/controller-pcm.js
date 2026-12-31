'use strict';

// The browser mixes input to mono. Prefer an AudioContext at 16 kHz, but also
// handle native rates such as 44.1/48 kHz without rounding each render quantum.
class PocketPcm extends AudioWorkletProcessor {
  constructor(options) {
    super();
    // The host numbers unmuted intervals. Only label audio after this worklet
    // receives the acknowledgement, never when the main thread sends a backlog.
    this.window = options?.processorOptions?.follow ? 0 : -1;
    this.size = (this.window === 0 ? 2 : 4) * 320;
    this.batch = new DataView(new ArrayBuffer(this.size * 2));
    this.samples = 0;
    this.phase = this.sum = this.peak = 0;
    this.done = false;
    this.port.onmessage = event => {
      if (this.window >= 0 && Number.isSafeInteger(event.data.window) && event.data.window >= 0) {
        // Keep the sequence continuous, but never relabel the previous interval's PCM.
        new Uint8Array(this.batch.buffer).fill(0);
        this.sum = this.peak = 0;
        this.window = event.data.window;
        return;
      }
      if (event.data !== 'finish' || this.done) return;
      this.done = true;
      if (this.samples) this.flush();
      this.port.postMessage({finished:true});
    };
  }
  flush() {
    const bytes = Math.ceil(this.samples / 320) * 640;
    const data = bytes === this.batch.byteLength ? this.batch.buffer : this.batch.buffer.slice(0,bytes);
    this.port.postMessage({data,peak:this.peak,time:currentTime,window:this.window}, [data]);
    this.batch = new DataView(new ArrayBuffer(this.size * 2));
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
        // Preserve the sample clock with silence while muted, waiting or changing intervals.
        if (this.window !== 0) this.sum += input * part;
        this.phase += part;
        left -= part;
        if (this.phase === sampleRate) {
          const value = Math.max(-1,Math.min(1,this.sum / sampleRate));
          this.peak = Math.max(this.peak,Math.abs(value));
          this.batch.setInt16(this.samples++ * 2, Math.round(value < 0 ? value * 32768 : value * 32767), true);
          this.phase = this.sum = 0;
          if (this.samples === this.size) this.flush();
        }
      }
    }
    // Leave the output silent. No local monitoring of the microphone.
    return true;
  }
}
registerProcessor('pocket-pcm',PocketPcm);
