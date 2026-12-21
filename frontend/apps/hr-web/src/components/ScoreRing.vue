<script setup lang="ts">
import { computed } from 'vue';

/**
 * 墨蓝环形分数仪（候选人匹配评分 / 面试综合评分）：
 * SVG circle —— 中性轨道（--zpy-surface-3）+ 墨蓝描边（--zpy-accent）+ 中心等宽大数字（.zpy-num）。
 */
const props = withDefaults(
  defineProps<{
    /** 分数（0-100；null 显示 --） */
    score: number | null;
    /** 外径（px） */
    size?: number;
    /** 描边宽度（px） */
    stroke?: number;
    /** 数字后的小单位 */
    unit?: string;
  }>(),
  {
    size: 148,
    stroke: 8,
    unit: '分',
  },
);

const clamped = computed<number>(() => {
  const value = props.score;
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return 0;
  }
  return Math.max(0, Math.min(100, value));
});

const center = computed(() => props.size / 2);
const radius = computed(() => (props.size - props.stroke) / 2);
const circumference = computed(() => 2 * Math.PI * radius.value);
const dashOffset = computed(() => circumference.value * (1 - clamped.value / 100));

const displayScore = computed<string>(() => {
  const value = props.score;
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '--';
  }
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
});

const valueFontSize = computed(() => `${Math.round(props.size * 0.24)}px`);
const rotateTransform = computed(() => `rotate(-90 ${center.value} ${center.value})`);
</script>

<template>
  <div class="score-ring" :style="{ width: `${size}px`, height: `${size}px` }">
    <svg
      class="score-ring-svg"
      :width="size"
      :height="size"
      :viewBox="`0 0 ${size} ${size}`"
      aria-hidden="true"
    >
      <circle
        class="score-ring-track"
        :cx="center"
        :cy="center"
        :r="radius"
        fill="none"
        :stroke-width="stroke"
      />
      <circle
        v-if="clamped > 0"
        class="score-ring-value"
        :cx="center"
        :cy="center"
        :r="radius"
        fill="none"
        :stroke-width="stroke"
        stroke-linecap="round"
        :stroke-dasharray="circumference"
        :stroke-dashoffset="dashOffset"
        :transform="rotateTransform"
      />
    </svg>
    <div class="score-ring-center">
      <span class="score-ring-number zpy-num" :style="{ fontSize: valueFontSize }">
        {{ displayScore }}
      </span>
      <span v-if="unit" class="score-ring-unit">{{ unit }}</span>
    </div>
  </div>
</template>

<style scoped>
.score-ring {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
}

.score-ring-svg {
  display: block;
}

.score-ring-track {
  stroke: var(--zpy-surface-3);
}

.score-ring-value {
  stroke: var(--zpy-accent);
}

.score-ring-center {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  line-height: 1;
}

.score-ring-number {
  font-weight: 500;
  color: var(--zpy-ink);
}

.score-ring-unit {
  font-size: 12px;
  color: var(--zpy-ink-3);
}
</style>
