import type { ReactNode } from 'react'
import { Crop, Download, MoreVertical, Palette, RotateCcw, Route, Share2, Video } from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import type { SheetKind } from '@/store/ui-store'
import type { ExportFormat } from '@/types'

export interface ExportRequest {
  share: boolean
  /** Image format; ignored for video. null uses the settings default. */
  format: ExportFormat | null
}

interface FloatingToolbarProps {
  isVideo: boolean
  disabled: boolean
  className: string
  onOpen: (sheet: Exclude<SheetKind, 'settings' | null>) => void
  onExport: (request: ExportRequest) => void
  onResetLayout: () => void
}

export function FloatingToolbar({ isVideo, disabled, className, onOpen, onExport, onResetLayout }: FloatingToolbarProps) {
  return (
    <div className={`pointer-events-none fixed inset-x-0 bottom-0 z-30 flex justify-center pb-[max(1rem,env(safe-area-inset-bottom))] ${className}`}>
      <div className="pointer-events-auto flex items-center gap-1 rounded-full border border-border/60 bg-card/90 p-2 shadow-2xl shadow-primary/10 backdrop-blur-xl max-[359px]:gap-0 max-[359px]:p-1">
        <ToolbarButton label="ルート・透かし情報" onClick={() => onOpen('info')} disabled={disabled}>
          <Route className="size-5" />
        </ToolbarButton>
        <ToolbarButton label="スタイル" onClick={() => onOpen('style')} disabled={disabled}>
          <Palette className="size-5" />
        </ToolbarButton>
        <ToolbarButton label="切り抜き・余白枠" onClick={() => onOpen('crop')} disabled={disabled}>
          <Crop className="size-5" />
        </ToolbarButton>
        <DropdownMenu>
          <Tooltip>
            <TooltipTrigger asChild>
              <DropdownMenuTrigger asChild>
                <Button variant="ghost" size="icon-lg" className="size-11 rounded-full" aria-label="保存メニュー" disabled={disabled}>
                  <MoreVertical className="size-5" />
                </Button>
              </DropdownMenuTrigger>
            </TooltipTrigger>
            <TooltipContent>その他</TooltipContent>
          </Tooltip>
          <DropdownMenuContent align="end" side="top" className="w-56">
            {isVideo ? (
              <DropdownMenuItem onClick={() => onExport({ share: false, format: null })}>
                <Video className="size-4" />
                動画で保存
              </DropdownMenuItem>
            ) : (
              <>
                <DropdownMenuItem onClick={() => onExport({ share: false, format: 'JPEG_95' })}>JPEGで保存</DropdownMenuItem>
                <DropdownMenuItem onClick={() => onExport({ share: false, format: 'PNG_LOSSLESS' })}>PNG（無劣化）で保存</DropdownMenuItem>
              </>
            )}
            <DropdownMenuSeparator />
            <DropdownMenuItem onClick={() => onExport({ share: true, format: null })}>
              <Share2 className="size-4" />
              共有して保存
            </DropdownMenuItem>
            <DropdownMenuItem onClick={onResetLayout}>
              <RotateCcw className="size-4" />
              透かしの位置・拡大率をリセット
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
        <div className="mx-1 h-8 w-px bg-border/70" />
        <ToolbarButton label="保存" onClick={() => onExport({ share: false, format: null })} disabled={disabled} primary>
          <Download className="size-5 sm:size-6" />
        </ToolbarButton>
      </div>
    </div>
  )
}

function ToolbarButton({ label, onClick, disabled, primary = false, children }: { label: string; onClick: () => void; disabled: boolean; primary?: boolean; children: ReactNode }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <Button
          variant={primary ? 'default' : 'ghost'}
          size={primary ? 'icon' : 'icon-lg'}
          className={primary ? 'size-14 rounded-full shadow-lg shadow-primary/30 max-[359px]:size-12' : 'size-11 rounded-full'}
          onClick={onClick}
          disabled={disabled}
          aria-label={label}
        >
          {children}
        </Button>
      </TooltipTrigger>
      <TooltipContent>{label}</TooltipContent>
    </Tooltip>
  )
}
