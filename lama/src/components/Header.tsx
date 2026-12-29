import { Badge } from "@/components/ui/badge";
import { Cpu, CheckCircle2, AlertCircle, Loader2 } from "lucide-react";

interface HeaderProps {
    isFFmpegLoaded: boolean;
    isFFmpegLoading: boolean;
    loadError: string | null;
}

export function Header({ isFFmpegLoaded, isFFmpegLoading, loadError }: HeaderProps) {
    return (
        <header className="h-16 border-b border-border bg-card/30 backdrop-blur-md flex items-center justify-between px-6 z-50">
            <div className="flex items-center gap-3">
                <div className="w-10 h-10 rounded-xl bg-primary/10 flex items-center justify-center border border-primary/20 group hover:scale-105 transition-transform">
                    <Cpu className="w-6 h-6 text-primary group-hover:rotate-12 transition-transform" />
                </div>
                <div>
                    <h1 className="text-xl font-bold bg-gradient-to-r from-foreground to-foreground/70 bg-clip-text text-transparent">
                        Rekam<span className="text-primary">Cut</span>
                    </h1>
                    <p className="text-[10px] text-muted-foreground font-medium uppercase tracking-wider">
                        Browser Video Editor
                    </p>
                </div>
            </div>

            <div className="flex items-center gap-4">
                <div className="flex items-center gap-2 px-3 py-1.5 rounded-full bg-background/50 border border-border shadow-sm">
                    <span className="text-xs font-medium text-muted-foreground mr-1">FFmpeg Status:</span>
                    {isFFmpegLoading ? (
                        <Badge variant="outline" className="flex items-center gap-1.5 animate-pulse border-blue-500/30 text-blue-500 bg-blue-500/5">
                            <Loader2 className="w-3 h-3 animate-spin" />
                            Loading engine...
                        </Badge>
                    ) : isFFmpegLoaded ? (
                        <Badge variant="outline" className="flex items-center gap-1.5 border-emerald-500/30 text-emerald-500 bg-emerald-500/5">
                            <CheckCircle2 className="w-3 h-3" />
                            Engine Ready
                        </Badge>
                    ) : loadError ? (
                        <Badge variant="outline" className="flex items-center gap-1.5 border-destructive/30 text-destructive bg-destructive/5" title={loadError}>
                            <AlertCircle className="w-3 h-3" />
                            Engine Error
                        </Badge>
                    ) : (
                        <Badge variant="outline" className="flex items-center gap-1.5 border-amber-500/30 text-amber-500 bg-amber-500/5">
                            <AlertCircle className="w-3 h-3" />
                            Not Loaded
                        </Badge>
                    )}
                </div>
            </div>
        </header>
    );
}
