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

    const cutVideo = useCallback(async (
        videoBlob: Blob,
        startTime: number,
        endTime: number
    ): Promise<Blob | null> => {
        if (!ffmpegRef.current || !isLoaded) {
            console.error('FFmpeg not loaded');
            return null;
        }

        try {
            const ffmpeg = ffmpegRef.current;
            const inputFileName = 'input.webm';
            const outputFileName = 'output.webm';

            // Write input file
            await ffmpeg.writeFile(inputFileName, await fetchFile(videoBlob));

            // Cut video using FFmpeg
            const duration = endTime - startTime;
            await ffmpeg.exec([
                '-i', inputFileName,
                '-ss', startTime.toString(),
                '-t', duration.toString(),
                '-c', 'copy',
                outputFileName
            ]);

            // Read output file
            const data = await ffmpeg.readFile(outputFileName);
            const blob = new Blob([new Uint8Array(data as Uint8Array).buffer], { type: 'video/webm' });

            // Cleanup
            await ffmpeg.deleteFile(inputFileName);
            await ffmpeg.deleteFile(outputFileName);

            return blob;
        } catch (error) {
            console.error('Error cutting video:', error);
            return null;
        }
    }, [isLoaded]);

    const concatenateVideos = useCallback(async (
        videoBlobs: Blob[],
        outputFormat: 'webm' | 'mp4' = 'mp4'
    ): Promise<Blob | null> => {
        if (!ffmpegRef.current || !isLoaded) {
            console.error('FFmpeg not loaded');
            return null;
        }

        if (videoBlobs.length === 0) return null;
        if (videoBlobs.length === 1) return videoBlobs[0];

        try {
            const ffmpeg = ffmpegRef.current;
            const inputFiles: string[] = [];
            const concatListContent: string[] = [];

            // Write all input files
            for (let i = 0; i < videoBlobs.length; i++) {
                const fileName = `input${i}.webm`;
                await ffmpeg.writeFile(fileName, await fetchFile(videoBlobs[i]));
                inputFiles.push(fileName);
                concatListContent.push(`file '${fileName}'`);
            }

            // Create concat list file
            const concatListFileName = 'concat_list.txt';
            await ffmpeg.writeFile(
                concatListFileName,
                new TextEncoder().encode(concatListContent.join('\n'))
            );

            // Concatenate videos
            const outputFileName = `output.${outputFormat}`;
            const codecArgs = outputFormat === 'mp4'
                ? ['-c:v', 'libx264', '-c:a', 'aac', '-strict', 'experimental']
                : ['-c', 'copy'];

            await ffmpeg.exec([
                '-f', 'concat',
                '-safe', '0',
                '-i', concatListFileName,
                ...codecArgs,
                outputFileName
            ]);

            // Read output file
            const data = await ffmpeg.readFile(outputFileName);
            const mimeType = outputFormat === 'mp4' ? 'video/mp4' : 'video/webm';
            const blob = new Blob([new Uint8Array(data as Uint8Array).buffer], { type: mimeType });

            // Cleanup
            for (const fileName of inputFiles) {
                await ffmpeg.deleteFile(fileName);
            }
            await ffmpeg.deleteFile(concatListFileName);
            await ffmpeg.deleteFile(outputFileName);

            return blob;
        } catch (error) {
            console.error('Error concatenating videos:', error);
            return null;
        }
    }, [isLoaded]);

    const splitVideoAtTime = useCallback(async (
        videoBlob: Blob,
        splitTime: number,
        totalDuration: number
    ): Promise<{ firstPart: Blob; secondPart: Blob } | null> => {
        if (!ffmpegRef.current || !isLoaded) {
            console.error('FFmpeg not loaded');
            return null;
        }

        try {
            const ffmpeg = ffmpegRef.current;
            const inputFileName = 'input.webm';
            const output1FileName = 'output1.webm';
            const output2FileName = 'output2.webm';

            await ffmpeg.writeFile(inputFileName, await fetchFile(videoBlob));

            // Log for debugging
            console.log(`Doing ACCURATE split at ${splitTime}s (Re-encoding)`);

            // Common flags for WebM VP9 encoding
            // -c:v libvpx-vp9: Use VP9 codec
            // -deadline realtime: Faster encoding
            // -cpu-used 8: Fastest CPU preset
            const encodeFlags = ['-c:v', 'libvpx-vp9', '-deadline', 'realtime', '-cpu-used', '8', '-c:a', 'copy'];

            // PART 1 (Start -> Split)
            await ffmpeg.exec([
                '-i', inputFileName,
                '-t', splitTime.toString(),
                ...encodeFlags,
                output1FileName
            ]);

            // PART 2 (Split -> End)
            // Using -ss BEFORE -i is faster seeking, but AFTER -i is accurate seeking.
            // For split correctness, we use AFTER -i combined with re-encoding.
            await ffmpeg.exec([
                '-ss', splitTime.toString(),
                '-i', inputFileName,
                ...encodeFlags,
                output2FileName
            ]);

            const data1 = await ffmpeg.readFile(output1FileName) as Uint8Array;
            const data2 = await ffmpeg.readFile(output2FileName) as Uint8Array;

            // Safety check
            if (data1.length < 100 || data2.length < 100) {
                throw new Error('FFmpeg generated invalid/empty output');
            }

            const firstPart = new Blob([new Uint8Array(data1)], { type: 'video/webm' });
            const secondPart = new Blob([new Uint8Array(data2)], { type: 'video/webm' });

            await ffmpeg.deleteFile(inputFileName);
            await ffmpeg.deleteFile(output1FileName);
            await ffmpeg.deleteFile(output2FileName);

            return { firstPart, secondPart };
        } catch (error) {
            console.error('Error splitting video:', error);
            // Cleanup attempt
            try {
                const ffmpeg = ffmpegRef.current;
                if (ffmpeg) {
                    await ffmpeg.deleteFile('input.webm').catch(() => { });
                    await ffmpeg.deleteFile('output1.webm').catch(() => { });
                    await ffmpeg.deleteFile('output2.webm').catch(() => { });
                }
            } catch (e) { }
            return null;
        }
    }, [isLoaded]);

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
