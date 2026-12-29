import React from 'react';
import { Loader2 } from 'lucide-react';
import {
    Dialog,
    DialogContent,
    DialogDescription,
    DialogHeader,
    DialogTitle,
} from '@/components/ui/dialog';
import { Progress } from '@/components/ui/progress';

interface FFmpegLoadingDialogProps {
    isOpen: boolean;
    progress: number;
    status: string;
}

/**
 * Dialog to show FFmpeg loading progress
 * Provides visual feedback during the ~30MB download
 */
export function FFmpegLoadingDialog({ isOpen, progress, status }: FFmpegLoadingDialogProps) {
    return (
        <Dialog open={isOpen}>
            <DialogContent className="sm:max-w-md" onPointerDownOutside={(e) => e.preventDefault()}>
                <DialogHeader>
                    <DialogTitle className="flex items-center gap-2">
                        <Loader2 className="h-5 w-5 animate-spin" />
                        Memuat FFmpeg
                    </DialogTitle>
                    <DialogDescription>
                        Mengunduh library pemrosesan video... Ini hanya dilakukan sekali.
                    </DialogDescription>
                </DialogHeader>

                <div className="space-y-4 py-4">
                    <Progress value={progress} className="w-full" />

                    <div className="text-sm text-muted-foreground text-center">
                        {status}
                    </div>

                    <div className="text-xs text-muted-foreground text-center">
                        {progress}% selesai
                    </div>
                </div>
            </DialogContent>
        </Dialog>
    );
}
