/** 合成的 16 kHz 單聲道 16-bit WAV（跟手機寫的同一種格式）。 */
function wav(seconds: number, sample: (index: number) => number): Uint8Array {
  const samples = Math.round(seconds * 16_000);
  const bytes = new Uint8Array(44 + samples * 2);
  const view = new DataView(bytes.buffer);
  const text = (offset: number, value: string) => bytes.set(new TextEncoder().encode(value), offset);
  text(0, "RIFF");
  view.setUint32(4, bytes.byteLength - 8, true);
  text(8, "WAVEfmt ");
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, 16_000, true);
  view.setUint32(28, 32_000, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  text(36, "data");
  view.setUint32(40, samples * 2, true);
  for (let index = 0; index < samples; index++) view.setInt16(44 + index * 2, sample(index), true);
  return bytes;
}

export const toneWav = (seconds: number): Uint8Array => wav(seconds, (index) => Math.round(Math.sin(index / 6) * 6000));
export const silentWav = (seconds: number): Uint8Array => wav(seconds, (index) => (index % 3) - 1);
