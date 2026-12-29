import { useRef, useState, useCallback } from 'react';
import { FFmpeg } from '@ffmpeg/ffmpeg';
import { fetchFile, toBlobURL } from '@ffmpeg/util';

export function useFFmpeg() {
    const ffmpegRef = useRef<FFmpeg | null>(null);
    const [isLoaded, setIsLoaded] = useState(false);
    const [isLoading, setIsLoading] = useState(false);
    const [loadError, setLoadError] = useState<string | null>(null);
    const [loadProgress, setLoadProgress] = useState(0);
    const [loadStatus, setLoadStatus] = useState('');

    const loadingRef = useRef(false);

    const load = useCallback(async () => {
        if (isLoaded || loadingRef.current) return true;

        loadingRef.current = true;
        setIsLoading(true);
        setLoadError(null);
        setLoadProgress(0);
        setLoadStatus('Mempersiapkan...');

        const loadLogic = async () => {
            try {
                const ffmpeg = new FFmpeg();

                ffmpeg.on('log', ({ message }) => {
                    console.log('FFmpeg:', message);
                });

                ffmpeg.on('progress', ({ progress }) => {
                    setLoadProgress(Math.round(progress * 100));
                });

                setLoadStatus('Mengunduh FFmpeg core...');
                const baseURL = 'https://cdn.jsdelivr.net/npm/@ffmpeg/core@0.12.6/dist/esm';

                const coreURL = await toBlobURL(`${baseURL}/ffmpeg-core.js`, 'text/javascript');
                const wasmURL = await toBlobURL(`${baseURL}/ffmpeg-core.wasm`, 'application/wasm');

                setLoadStatus('Menginisialisasi FFmpeg...');
                await ffmpeg.load({
                    coreURL,
                    wasmURL,
                });

                ffmpegRef.current = ffmpeg;
                setIsLoaded(true);
                setIsLoading(false);
                loadingRef.current = false;
                setLoadStatus('Selesai!');
                return true;
            } catch (err) {
                loadingRef.current = false;
                throw err;
            }
        };

        try {
            const timeoutPromise = new Promise((_, reject) =>
                setTimeout(() => reject(new Error('Load timed out (60s)')), 60000)
            );

            await Promise.race([loadLogic(), timeoutPromise]);
            return true;
        } catch (error) {
            const errorMessage = error instanceof Error ? error.message : 'Failed to load FFmpeg';
            setLoadError(errorMessage);
            setIsLoading(false);
            loadingRef.current = false;
            setLoadProgress(0);
            setLoadStatus('');
            console.error('FFmpeg load error:', error);
            return false;
        }
    }, [isLoaded]); // Only depend on isLoaded to prevent loops

    const terminate = useCallback(() => {
        if (ffmpegRef.current) {
            try {
                ffmpegRef.current.terminate();
            } catch (e) {
                console.error('Termination error:', e);
            }
            ffmpegRef.current = null;
            setIsLoaded(false);
            loadingRef.current = false;
        }
    }, []);

    const cutVideo = useCallback(async (
        videoBlob: Blob,
        startTime: number,
        endTime: number
    ): Promise<Blob | null> => {
        if (!videoBlob) {
            console.error('No video blob provided');
            return null;
        }
        if (!ffmpegRef.current || !isLoaded) {
            // Auto reload attempt
            await load();
            if (!ffmpegRef.current) return null;
        }

        try {
            const ffmpeg = ffmpegRef.current!;
            const inputFileName = 'input.webm';
            const outputFileName = 'output.webm';

            await ffmpeg.writeFile(inputFileName, await fetchFile(videoBlob));

            await ffmpeg.exec([
                '-i', inputFileName,
                '-ss', startTime.toString(),
                '-t', (endTime - startTime).toString(),
                '-c', 'copy',
                outputFileName
            ]);

            const data = await ffmpeg.readFile(outputFileName) as Uint8Array;
            const blob = new Blob([data.buffer as ArrayBuffer], { type: 'video/webm' });

            await ffmpeg.deleteFile(inputFileName);
            await ffmpeg.deleteFile(outputFileName);

            return blob;
        } catch (error) {
            console.error('Error cutting video:', error);
            terminate(); // Fatal error, restart engine
            return null;
        }
    }, [isLoaded, load, terminate]);

    const concatenateVideos = useCallback(async (
        videoBlobs: Blob[],
        outputFormat: 'webm' | 'mp4' = 'webm'
    ): Promise<Blob | null> => {
        if (!videoBlobs || videoBlobs.length === 0) return null;

        // Filter invalid blobs
        const validBlobs = videoBlobs.filter(b => b instanceof Blob);
        if (validBlobs.length === 0) {
            console.error('No valid blobs to concat');
            return null;
        }

        if (!ffmpegRef.current || !isLoaded) {
            await load();
            if (!ffmpegRef.current) return null;
        }

        try {
            const ffmpeg = ffmpegRef.current!;
            const inputFiles: string[] = [];
            const concatListContent: string[] = [];

            // Write files sequentially to manage memory
            for (let i = 0; i < validBlobs.length; i++) {
                const fileName = `input${i}.webm`;
                try {
                    await ffmpeg.writeFile(fileName, await fetchFile(validBlobs[i]));
                    inputFiles.push(fileName);
                    concatListContent.push(`file '${fileName}'`);
                } catch (e) {
                    console.error('Error writing file to WASM:', e);
                    // Abort if we can't write a file
                    throw e;
                }
            }

            const concatListFileName = 'concat_list.txt';
            await ffmpeg.writeFile(
                concatListFileName,
                new TextEncoder().encode(concatListContent.join('\n'))
            );

            const outputFileName = `output.${outputFormat}`;
            // Use Copy for WebM (Fast/Low Mem), Re-encode for MP4
            // If WebM copy crashes, it usually means bad inputs, but we try standard copy first.
            const codecArgs = outputFormat === 'mp4'
                ? ['-c:v', 'libx264', '-preset', 'ultrafast', '-c:a', 'aac', '-strict', 'experimental']
                : ['-c', 'copy'];

            const code = await ffmpeg.exec([
                '-f', 'concat',
                '-safe', '0',
                '-i', concatListFileName,
                '-c', 'copy', // Use stream copy for speed
                '-avoid_negative_ts', 'make_zero', // Force timestamps to start at 0
                '-fflags', '+genpts', // Generate new presentation timestamps
                outputFileName
            ]);

            if (code !== 0) {
                throw new Error('FFmpeg exited with error code ' + code);
            }

            const data = await ffmpeg.readFile(outputFileName) as Uint8Array;
            const mimeType = outputFormat === 'mp4' ? 'video/mp4' : 'video/webm';
            const blob = new Blob([data.buffer as ArrayBuffer], { type: mimeType });

            // CLEANUP
            try {
                for (const fileName of inputFiles) await ffmpeg.deleteFile(fileName);
                await ffmpeg.deleteFile(concatListFileName);
                await ffmpeg.deleteFile(outputFileName);
            } catch (e) { }

            return blob;
        } catch (error) {
            console.error('Error concatenating videos:', error);
            terminate(); // Fatal memory error likely needed reset
            return null;
        }
    }, [isLoaded, load, terminate]);

    const splitVideoAtTime = useCallback(async (
        videoBlob: Blob,
        splitTime: number,
        totalDuration: number
    ): Promise<{ firstPart: Blob; secondPart: Blob } | null> => {
        if (!videoBlob) return null;

        if (!ffmpegRef.current || !isLoaded) {
            await load();
            if (!ffmpegRef.current) return null;
        }

        try {
            const ffmpeg = ffmpegRef.current!;
            const inputFileName = 'split_input.webm'; // Unique names to prevent collision
            const output1FileName = 'split_out1.webm';
            const output2FileName = 'split_out2.webm';

            await ffmpeg.writeFile(inputFileName, await fetchFile(videoBlob));

            // Flags for robust splitting (Re-encode)
            const encodeFlags = ['-c:v', 'libvpx-vp9', '-deadline', 'realtime', '-cpu-used', '8', '-c:a', 'copy'];

            // PART 1
            await ffmpeg.exec([
                '-i', inputFileName,
                '-t', splitTime.toString(),
                ...encodeFlags,
                output1FileName
            ]);

            // PART 2
            await ffmpeg.exec([
                '-ss', splitTime.toString(),
                '-i', inputFileName,
                ...encodeFlags,
                output2FileName
            ]);

            const data1 = await ffmpeg.readFile(output1FileName) as Uint8Array;
            const data2 = await ffmpeg.readFile(output2FileName) as Uint8Array;

            // Strict Validation
            if (data1.length < 100 || data2.length < 100) throw new Error('Empty output');

            const firstPart = new Blob([data1.buffer as ArrayBuffer], { type: 'video/webm' });
            const secondPart = new Blob([data2.buffer as ArrayBuffer], { type: 'video/webm' });

            // Cleanup
            await ffmpeg.deleteFile(inputFileName);
            await ffmpeg.deleteFile(output1FileName);
            await ffmpeg.deleteFile(output2FileName);

            return { firstPart, secondPart };
        } catch (error) {
            console.error('Split Error:', error);
            terminate(); // Restart engine for safety
            return null;
        }
    }, [isLoaded, load, terminate]);

    return {
        load,
        isLoaded,
        isLoading,
        loadError,
        loadProgress,
        loadStatus,
        cutVideo,
        concatenateVideos,
        splitVideoAtTime,
    };
}
