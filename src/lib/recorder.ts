import {
  AppendOnlyStreamTarget,
  CanvasSource,
  MediaStreamAudioTrackSource,
  MediaStreamVideoTrackSource,
  Mp4OutputFormat,
  Output,
  Quality,
  getFirstEncodableAudioCodec,
  getFirstEncodableVideoCodec,
  type VideoCodec,
  type VideoEncodingConfig,
} from 'mediabunny';
import type { Presenter } from './present.ts';
import { addChunk } from './store.ts';

export class Unsupported extends Error {}

export async function pickCodecs(width: number, height: number) {
  if (!('VideoEncoder' in window) || !('AudioEncoder' in window)) throw new Unsupported();
  const [video, audio] = await Promise.all([
    getFirstEncodableVideoCodec(['avc', 'vp9', 'av1'], { width, height }),
    getFirstEncodableAudioCodec(['aac', 'opus']),
  ]);
  if (!video || !audio) throw new Unsupported();
  return { video, audio };
}

const VIDEO_RATE = 5e6;
const AUDIO_RATE = 128e3;
/** Perkiraan bita per detik rekaman. */
export const BYTES_PER_SECOND = (VIDEO_RATE + AUDIO_RATE) / 8;

/** Dipakai juga saat menyimpan, karena potongan hanya bisa disalin kalau pengaturannya sama. */
export const videoSettings = (codec: VideoCodec): VideoEncodingConfig => ({
  codec,
  quality: new Quality({ bitrate: VIDEO_RATE }),
  keyFrameInterval: 1,
  latencyMode: 'realtime',
  sizeChangeBehavior: 'contain',
});

export type Recording = { stop(): Promise<void> };

/**
 * Merekam ke MP4 terpecah. Tiap pecahan (sekitar satu detik) langsung masuk
 * IndexedDB, jadi kalau halaman mati yang hilang hanya detik terakhir.
 * Dengan `presenter`, gambarnya dari gabungan layar dan muka. Suaranya tetap dari mic.
 */
export async function record(
  stream: MediaStream,
  clip: string,
  onFail: (e: unknown) => void,
  presenter: Presenter | null = null,
): Promise<Recording> {
  const [v] = stream.getVideoTracks();
  const [a] = stream.getAudioTracks();
  const { width = 1280, height = 720 } = presenter ? presenter.canvas : v.getSettings();
  const codecs = await pickCodecs(width, height);

  const output = new Output({
    format: new Mp4OutputFormat({ fastStart: 'fragmented', minimumFragmentDuration: 1 }),
    target: new AppendOnlyStreamTarget(
      new WritableStream<Uint8Array>({
        // Disalin karena penyimpanannya menyusul setelah penulis memakai ulang bufernya.
        write: async (data) => void (await addChunk(clip, data.slice())),
      }),
    ),
  });
  const video = presenter
    ? new CanvasSource(presenter.canvas, videoSettings(codecs.video))
    : new MediaStreamVideoTrackSource(v as MediaStreamVideoTrack, videoSettings(codecs.video));
  const audio = new MediaStreamAudioTrackSource(a as MediaStreamAudioTrack, {
    codec: codecs.audio,
    quality: new Quality({ bitrate: AUDIO_RATE }),
  });

  let done = false;
  let adding: Promise<void> | null = null;
  const fail = (e: unknown) => {
    if (done) return;
    done = true;
    if (presenter) presenter.onFrame = null;
    void output.cancel().catch(() => {});
    onFail(e);
  };
  if (video instanceof MediaStreamVideoTrackSource) video.errorPromise.catch(fail);
  audio.errorPromise.catch(fail);

  output.addVideoTrack(video);
  output.addAudioTrack(audio);
  const began = performance.now();
  // Suara dari Mediabunny dihitung dari titik nol ini juga, supaya bibir dan suara tetap pas.
  if (presenter) (output as unknown as { _firstMediaStreamTimestamp: number })._firstMediaStreamTimestamp = began / 1000;
  await output.start();
  if (presenter && video instanceof CanvasSource) {
    let last = -1;
    presenter.onFrame = () => {
      // Laptop yang kewalahan melewatkan gambar, bukan menumpuknya.
      if (adding || done) return;
      const now = last < 0 ? 0 : (performance.now() - began) / 1000;
      if (now <= last) return;
      last = now;
      adding = video.add(now, 1 / 30).catch(fail).finally(() => (adding = null));
    };
  }

  return {
    async stop() {
      if (done) return;
      if (presenter) presenter.onFrame = null;
      await adding;
      if (done) return;
      done = true;
      await output.finalize();
    },
  };
}
