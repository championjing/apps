/** 浅色背景上区分度较高的一组颜色，避开过浅的黄色系 */
export const PALETTE = [
  '#2563EB', // 蓝
  '#EA580C', // 橙
  '#16A34A', // 绿
  '#9333EA', // 紫
  '#DB2777', // 玫红
  '#0891B2', // 青
  '#CA8A04', // 琥珀
  '#4F46E5', // 靛
  '#0D9488', // 蓝绿
  '#DC2626', // 红
  '#7C3AED',
  '#65A30D',
]

export function pickColor(used: string[]): string {
  for (const color of PALETTE) {
    if (!used.includes(color)) return color
  }
  return PALETTE[used.length % PALETTE.length]
}

export function hexToRgba(hex: string, alpha: number): string {
  const value = hex.replace('#', '')
  const r = parseInt(value.slice(0, 2), 16)
  const g = parseInt(value.slice(2, 4), 16)
  const b = parseInt(value.slice(4, 6), 16)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}
