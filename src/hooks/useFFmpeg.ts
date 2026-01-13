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

    const load = useCallback(async () => {
        if (isLoaded || isLoading) return true;

        setIsLoading(true);
        setLoadError(null);
        setLoadProgress(0);
        setLoadStatus('Mempersiapkan...');

        const loadLogic = async () => {
            const ffmpeg = new FFmpeg();

            // Set up logging for progress tracking
            ffmpeg.on('log', ({ message }) => {
                console.log('FFmpeg:', message);
            });

            setLoadStatus('Mengunduh FFmpeg core...');
            setLoadProgress(20);

            // Load FFmpeg core with progress tracking
            // Menggunakan jsDelivr sebagai alternatif unpkg yang lebih stabil
            const baseURL = 'https://cdn.jsdelivr.net/npm/@ffmpeg/core@0.12.6/dist/umd';

            setLoadStatus('Mengunduh core JavaScript...');
            const coreURL = await toBlobURL(`${baseURL}/ffmpeg-core.js`, 'text/javascript');
            setLoadProgress(50);

            setLoadStatus('Mengunduh WebAssembly...');
            const wasmURL = await toBlobURL(`${baseURL}/ffmpeg-core.wasm`, 'application/wasm');
            setLoadProgress(70);

            setLoadStatus('Menginisialisasi FFmpeg...');
            await ffmpeg.load({
                coreURL,
                wasmURL,
            });

            setLoadProgress(100);
            setLoadStatus('Selesai!');

            ffmpegRef.current = ffmpeg;
            setIsLoaded(true);
            setIsLoading(false);
            return true;
        };

        try {
            // Add 60s timeout
            const timeoutPromise = new Promise((_, reject) =>
                setTimeout(() => reject(new Error('Load timed out (60s)')), 60000)
            );

            await Promise.race([loadLogic(), timeoutPromise]);
            return true;
        } catch (error) {
            const errorMessage = error instanceof Error ? error.message : 'Failed to load FFmpeg';
            setLoadError(errorMessage);
            setIsLoading(false);
            setLoadProgress(0);
            setLoadStatus('');
            console.error('FFmpeg load error:', error);
            return false;
        }
    }, [isLoaded, isLoading]);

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

            // Write input file
            await ffmpeg.writeFile(inputFileName, await fetchFile(videoBlob));

            // First part: from start to splitTime
            await ffmpeg.exec([
                '-i', inputFileName,
                '-t', splitTime.toString(),
                '-c', 'copy',
                output1FileName
            ]);

            // Second part: from splitTime to end
            const secondPartDuration = totalDuration - splitTime;
            await ffmpeg.exec([
                '-i', inputFileName,
                '-ss', splitTime.toString(),
                '-t', secondPartDuration.toString(),
                '-c', 'copy',
                output2FileName
            ]);

            // Read output files
            const data1 = await ffmpeg.readFile(output1FileName);
            const data2 = await ffmpeg.readFile(output2FileName);

            const firstPart = new Blob([new Uint8Array(data1 as Uint8Array).buffer], { type: 'video/webm' });
            const secondPart = new Blob([new Uint8Array(data2 as Uint8Array).buffer], { type: 'video/webm' });

            // Cleanup
            await ffmpeg.deleteFile(inputFileName);
            await ffmpeg.deleteFile(output1FileName);
            await ffmpeg.deleteFile(output2FileName);

            return { firstPart, secondPart };
        } catch (error) {
            console.error('Error splitting video:', error);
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
