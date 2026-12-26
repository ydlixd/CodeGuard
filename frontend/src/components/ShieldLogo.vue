<template>
  <svg :width="size" :height="size" viewBox="0 0 48 48" role="img" aria-label="盾牌标志">
    <defs>
      <linearGradient :id="gid" x1="0" y1="0" x2="0.35" y2="1">
        <stop offset="0%" :stop-color="top" />
        <stop offset="55%" :stop-color="mid" />
        <stop offset="100%" :stop-color="bottom" />
      </linearGradient>
      <linearGradient :id="gid + '-c'" x1="0" y1="0" x2="1" y2="1">
        <stop offset="0%" :stop-color="accent" />
        <stop offset="100%" :stop-color="fg" />
      </linearGradient>
    </defs>

    <!-- 盾牌主体：深色渐变，不使用白色底 -->
    <path d="M24 2.6 5.8 9.4v12.4C5.8 33.6 13.5 42.3 24 45.4c10.5-3.1 18.2-11.8 18.2-23.6V9.4L24 2.6Z"
          :fill="`url(#${gid})`" :stroke="stroke" stroke-width="1.1" stroke-linejoin="round" />
    <!-- 内圈描边：增强层次，避免大面积纯色 -->
    <path d="M24 6.2 9.4 11.7v10.2c0 9.8 6.3 17 14.6 19.7 8.3-2.7 14.6-9.9 14.6-19.7V11.7L24 6.2Z"
          fill="none" :stroke="ring" stroke-width="0.9" stroke-linejoin="round" />
    <!-- 顶部高光 -->
    <path d="M24 2.6 5.8 9.4v3.1L24 5.9l18.2 6.6V9.4L24 2.6Z" fill="#ffffff" fill-opacity="0.10" />
    <!-- 对勾 -->
    <path d="m16.1 24.2 5.7 5.7 11.2-11.7" :stroke="`url(#${gid}-c)`" stroke-width="3.9"
          stroke-linecap="round" stroke-linejoin="round" fill="none" />
    <!-- 右下小切角，弱化方块感 -->
    <circle cx="35.4" cy="34.6" r="1.5" :fill="accent" fill-opacity="0.55" />
  </svg>
</template>

<script setup>
// 码盾品牌标志：深色盾牌 + 渐变色对勾，纯内联 SVG。
// 深浅底通用：默认在深色顶栏与浅色卡片上都能看出轮廓（外描边 + 内圈 + 顶部高光）。
let seq = 0
const props = defineProps({
  size: { type: [Number, String], default: 28 },
  top: { type: String, default: '#1c4a78' },
  mid: { type: String, default: '#123252' },
  bottom: { type: String, default: '#08182b' },
  accent: { type: String, default: '#5fd0a8' },
  fg: { type: String, default: '#e8f3ff' },
  ring: { type: String, default: 'rgba(140,196,255,.42)' },
  stroke: { type: String, default: 'rgba(255,255,255,.30)' }
})
const gid = `cg-shield-${Date.now().toString(36)}-${(seq++).toString(36)}-${Math.random().toString(36).slice(2, 6)}`
</script>
