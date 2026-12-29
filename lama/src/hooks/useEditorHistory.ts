import { useState, useCallback } from 'react';
import { Clip, HistoryState } from '@/types/editor';

const MAX_HISTORY = 50;

export function useEditorHistory(initialClips: Clip[] = []) {
  const [history, setHistory] = useState<HistoryState[]>([{ clips: initialClips }]);
  const [currentIndex, setCurrentIndex] = useState(0);

  const canUndo = currentIndex > 0;
  const canRedo = currentIndex < history.length - 1;

  const pushState = useCallback((clips: Clip[]) => {
    setHistory(prev => {
      // Remove any future states if we're not at the end
      const newHistory = prev.slice(0, currentIndex + 1);
      // Add new state
      newHistory.push({ clips: JSON.parse(JSON.stringify(clips)) });
      // Limit history size
      if (newHistory.length > MAX_HISTORY) {
        newHistory.shift();
        return newHistory;
      }
      return newHistory;
    });
    setCurrentIndex(prev => Math.min(prev + 1, MAX_HISTORY - 1));
  }, [currentIndex]);

  const undo = useCallback((): Clip[] | null => {
    if (!canUndo) return null;
    const newIndex = currentIndex - 1;
    setCurrentIndex(newIndex);
    return JSON.parse(JSON.stringify(history[newIndex].clips));
  }, [canUndo, currentIndex, history]);

  const redo = useCallback((): Clip[] | null => {
    if (!canRedo) return null;
    const newIndex = currentIndex + 1;
    setCurrentIndex(newIndex);
    return JSON.parse(JSON.stringify(history[newIndex].clips));
  }, [canRedo, currentIndex, history]);

  const reset = useCallback((clips: Clip[] = []) => {
    setHistory([{ clips: JSON.parse(JSON.stringify(clips)) }]);
    setCurrentIndex(0);
  }, []);

  return {
    canUndo,
    canRedo,
    pushState,
    undo,
    redo,
    reset,
  };
}
