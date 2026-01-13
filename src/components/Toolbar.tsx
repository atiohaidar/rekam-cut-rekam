import React from 'react';
import {
  Scissors,
  Trash2,
  Undo2,
  Redo2,
  Download,
  ZoomIn,
  ZoomOut,
  XCircle,
  ChevronsLeft,
} from 'lucide-react';
import { Button } from '@/components/ui/button';
import {
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from '@/components/ui/tooltip';

interface ToolbarProps {
  canUndo: boolean;
  canRedo: boolean;
  canDelete: boolean;
  canCut: boolean;
  canExport: boolean;
  canDeleteAll: boolean;
  isExporting: boolean;
  zoom: number;
  onUndo: () => void;
  onRedo: () => void;
  onDelete: () => void;
  onDeleteAll: () => void;
  onCut: () => void;
  onCompact: () => void;
  onExport: () => void;
  onZoomIn: () => void;
  onZoomOut: () => void;
}

export function Toolbar({
  canUndo,
  canRedo,
  canDelete,
  canCut,
  canExport,
  canDeleteAll,
  isExporting,
  zoom,
  onUndo,
  onRedo,
  onDelete,
  onDeleteAll,
  onCut,
  onCompact,
  onExport,
  onZoomIn,
  onZoomOut,
}: ToolbarProps) {
  return (
    <div className="flex items-center justify-between">
      <div className="toolbar">
        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onUndo}
              disabled={!canUndo}
              className="toolbar-btn"
            >
              <Undo2 className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Undo (Ctrl+Z)</TooltipContent>
        </Tooltip>

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onRedo}
              disabled={!canRedo}
              className="toolbar-btn"
            >
              <Redo2 className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Redo (Ctrl+Y)</TooltipContent>
        </Tooltip>

        <div className="w-px h-6 bg-border mx-1" />

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onCut}
              disabled={!canCut}
              className="toolbar-btn"
            >
              <Scissors className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Potong di playhead</TooltipContent>
        </Tooltip>

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onCompact}
              disabled={!canDeleteAll}
              className="toolbar-btn"
            >
              <ChevronsLeft className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Rapatkan ke Awal</TooltipContent>
        </Tooltip>

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onDelete}
              disabled={!canDelete}
              className="toolbar-btn"
            >
              <Trash2 className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Hapus (Delete)</TooltipContent>
        </Tooltip>

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onDeleteAll}
              disabled={!canDeleteAll}
              className="toolbar-btn text-destructive hover:text-destructive"
            >
              <XCircle className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Hapus Semua</TooltipContent>
        </Tooltip>

        <div className="w-px h-6 bg-border mx-1" />

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onZoomOut}
              disabled={zoom <= 10}
              className="toolbar-btn"
            >
              <ZoomOut className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Zoom Out</TooltipContent>
        </Tooltip>

        <span className="px-2 text-xs text-muted-foreground min-w-[50px] text-center">
          {Math.round(zoom)}px/s
        </span>

        <Tooltip>
          <TooltipTrigger asChild>
            <Button
              variant="ghost"
              size="icon"
              onClick={onZoomIn}
              disabled={zoom >= 200}
              className="toolbar-btn"
            >
              <ZoomIn className="h-4 w-4" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Zoom In</TooltipContent>
        </Tooltip>
      </div>

      <Button
        onClick={onExport}
        disabled={!canExport || isExporting}
        className="bg-primary hover:bg-primary/90 text-primary-foreground"
      >
        <Download className="h-4 w-4 mr-2" />
        {isExporting ? 'Mengekspor...' : 'Export WebM'}
      </Button>
    </div>
  );
}
