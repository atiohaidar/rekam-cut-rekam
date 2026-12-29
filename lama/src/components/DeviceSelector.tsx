import React from 'react';
import { Camera, Mic, RefreshCw } from 'lucide-react';
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from '@/components/ui/select';
import { Button } from '@/components/ui/button';
import { MediaDevices } from '@/types/editor';

interface DeviceSelectorProps {
  devices: MediaDevices;
  onVideoDeviceChange: (deviceId: string) => void;
  onAudioDeviceChange: (deviceId: string) => void;
  onRefresh: () => void;
  disabled?: boolean;
}

export function DeviceSelector({
  devices,
  onVideoDeviceChange,
  onAudioDeviceChange,
  onRefresh,
  disabled,
}: DeviceSelectorProps) {
  return (
    <div className="device-selector space-y-4">
      <div className="flex items-center justify-between">
        <h3 className="text-sm font-medium text-foreground">Pengaturan Perangkat</h3>
        <Button
          variant="ghost"
          size="icon"
          onClick={onRefresh}
          disabled={disabled}
          className="h-8 w-8 text-muted-foreground hover:text-foreground"
        >
          <RefreshCw className="h-4 w-4" />
        </Button>
      </div>

      <div className="space-y-3">
        <div className="space-y-1.5">
          <label className="flex items-center gap-2 text-xs text-muted-foreground">
            <Camera className="h-3.5 w-3.5" />
            Kamera
          </label>
          <Select
            value={devices.selectedVideoDeviceId || ''}
            onValueChange={onVideoDeviceChange}
            disabled={disabled || devices.videoDevices.length === 0}
          >
            <SelectTrigger className="w-full bg-secondary/50 border-border">
              <SelectValue placeholder="Pilih kamera..." />
            </SelectTrigger>
            <SelectContent>
              {devices.videoDevices.map((device) => (
                <SelectItem key={device.deviceId} value={device.deviceId}>
                  {device.label || `Kamera ${devices.videoDevices.indexOf(device) + 1}`}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>

        <div className="space-y-1.5">
          <label className="flex items-center gap-2 text-xs text-muted-foreground">
            <Mic className="h-3.5 w-3.5" />
            Mikrofon
          </label>
          <Select
            value={devices.selectedAudioDeviceId || ''}
            onValueChange={onAudioDeviceChange}
            disabled={disabled || devices.audioDevices.length === 0}
          >
            <SelectTrigger className="w-full bg-secondary/50 border-border">
              <SelectValue placeholder="Pilih mikrofon..." />
            </SelectTrigger>
            <SelectContent>
              {devices.audioDevices.map((device) => (
                <SelectItem key={device.deviceId} value={device.deviceId}>
                  {device.label || `Mikrofon ${devices.audioDevices.indexOf(device) + 1}`}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </div>
      </div>
    </div>
  );
}
