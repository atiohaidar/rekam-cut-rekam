import { useEffect, useState, useRef, useLayoutEffect } from 'react';
import { Timeline, TimelineRow, TimelineAction } from '@xzdarcy/react-timeline-editor';
import { Clip, Selection } from '@/types/editor';

interface AdvancedTimelineProps {
    clips: Clip[];
    playheadPosition: number;
    onPlayheadChange: (time: number) => void;
    onClipMove: (clipId: string, newStartTime: number) => void;
    onClipSelect: (clipId: string, multi?: boolean) => void;
    onSelectionChange: (selection: Selection | null) => void;
    selectedClipIds: string[];
    zoom: number;
}

const CustomEffect = ({ text, selected }: { effectId: string; text: string; selected: boolean }) => {
    return (
        <div className={`w-full h-full rounded overflow-hidden relative group transition-all duration-200 ${selected
            ? 'bg-primary/40 border-2 border-primary ring-2 ring-primary/20'
            : 'bg-primary/20 border border-primary/40 hover:bg-primary/30'
            }`}>
            <div className="px-2 py-1 text-[10px] text-foreground font-medium z-10 relative truncate">
                {text}
            </div>
        </div>
    );
};

export function AdvancedTimeline({
    clips,
    playheadPosition,
    onPlayheadChange,
    onClipMove,
    onClipSelect,
    onSelectionChange,
    selectedClipIds,
    zoom
}: AdvancedTimelineProps) {
    const timelineState = useRef<any>(null);
    const containerRef = useRef<HTMLDivElement>(null);
    const [mockData, setMockData] = useState<TimelineRow[]>([]);
    const [dimensions, setDimensions] = useState({
        width: typeof window !== 'undefined' ? window.innerWidth : 1200,
        height: 95
    });

    // Forced measurement using LayoutEffect to prevent the "gap" issue
    useLayoutEffect(() => {
        const updateSize = () => {
            if (containerRef.current) {
                // Using getBoundingClientRect for sub-pixel accuracy
                const rect = containerRef.current.getBoundingClientRect();
                setDimensions({
                    width: rect.width || window.innerWidth,
                    height: 95
                });
            }
        };

        window.addEventListener('resize', updateSize);
        updateSize(); // Initial measurement

        // Polling as a fallback because video editors often have complex flex layouts
        const timer = setTimeout(updateSize, 100);

        return () => {
            window.removeEventListener('resize', updateSize);
            clearTimeout(timer);
        };
    }, []);

    useEffect(() => {
        const rowData: TimelineRow = {
            id: 'track-0',
            actions: clips.map(clip => ({
                id: clip.id,
                start: clip.startTime,
                end: clip.startTime + clip.duration,
                effectId: 'clipEffect',
                data: { title: `Clip ${clip.id.slice(0, 4)}`, src: clip.url }
            })),
        };
        setMockData([rowData]);
    }, [clips]);

    useEffect(() => {
        if (timelineState.current) {
            timelineState.current.setTime(playheadPosition);
        }
    }, [playheadPosition]);

    return (
        <div ref={containerRef} className="w-full overflow-hidden bg-[#09090b] h-[95px] relative border-t border-border/50">
            <Timeline
                ref={timelineState}
                editorData={mockData}
                width={dimensions.width}
                height={dimensions.height}
                scale={1}
                scaleWidth={zoom}
                autoScroll={true}
                effects={{
                    clipEffect: {
                        id: 'clipEffect',
                        name: 'Video Clip',
                    }
                }}
                getActionRender={(action: TimelineAction) => {
                    const isSelected = selectedClipIds.includes(action.id);
                    return <CustomEffect
                        effectId={action.effectId}
                        text={(action as any).data?.title || 'Clip'}
                        selected={isSelected}
                    />;
                }}
                {...({
                    selectedIds: selectedClipIds,
                    onSelect: (ids: string[]) => {
                        if (ids && ids.length > 0) {
                            onClipSelect(ids[0], ids.length > 1);
                        } else {
                            if (selectedClipIds.length > 0) onSelectionChange(null);
                        }
                    },
                    onChange: (data: any) => {
                        setMockData(data);
                        data.forEach((row: any) => {
                            row.actions.forEach((action: any) => {
                                const original = clips.find(c => c.id === action.id);
                                if (original && Math.abs(original.startTime - action.start) > 0.001) {
                                    onClipMove(action.id, action.start);
                                }
                            });
                        });
                    },
                    onClickTimeArea: (time: number) => {
                        onPlayheadChange(time);
                        return true;
                    },
                    onCursorDrag: (time: number) => {
                        onPlayheadChange(time);
                    }
                } as any)}
            />
        </div>
    );
}
