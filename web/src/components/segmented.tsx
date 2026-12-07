import type { ReactNode } from 'react'
import { ToggleGroup, ToggleGroupItem } from '@/components/ui/toggle-group'
import { CORNER_LABELS, type Corner } from '@/types'

interface SegmentedProps<T extends string> {
  value: T
  labels: Record<T, string>
  icons?: Record<T, ReactNode>
  onChange: (value: T) => void
  ariaLabel: string
}

export function Segmented<T extends string>({ value, labels, icons, onChange, ariaLabel }: SegmentedProps<T>) {
  const keys = Object.keys(labels) as T[]
  return (
    <ToggleGroup
      type="single"
      value={value}
      onValueChange={(next) => onChange(keys.find((key) => key === next) ?? value)}
      variant="outline"
      spacing={1}
      aria-label={ariaLabel}
      className="flex w-full items-stretch rounded-full border-0 bg-secondary/70 p-1"
    >
      {keys.map((key) => (
        <ToggleGroupItem
          key={key}
          value={key}
          className="h-11 min-w-0 flex-1 basis-0 justify-center gap-1 rounded-full border-0 bg-transparent px-1 text-xs font-medium text-muted-foreground shadow-none data-[state=on]:bg-primary data-[state=on]:text-primary-foreground sm:h-10 sm:gap-1.5 sm:px-2 sm:text-sm"
        >
          {icons && <span className="hidden shrink-0 sm:inline-flex">{icons[key]}</span>}
          <span className="truncate">{labels[key]}</span>
        </ToggleGroupItem>
      ))}
    </ToggleGroup>
  )
}

export function CornerPicker({ value, onChange, ariaLabel }: { value: Corner; onChange: (corner: Corner) => void; ariaLabel: string }) {
  return <Segmented ariaLabel={ariaLabel} labels={CORNER_LABELS} value={value} onChange={onChange} />
}
