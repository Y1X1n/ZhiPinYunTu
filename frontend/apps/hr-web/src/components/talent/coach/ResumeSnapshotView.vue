<script setup lang="ts">
import { computed, ref } from 'vue';
import { publicResumeEntries } from './coachShared';

const props = withDefaults(
  defineProps<{
    resume?: Record<string, unknown> | null;
    compact?: boolean;
    maxCollapsed?: number;
  }>(),
  {
    resume: null,
    compact: false,
    maxCollapsed: 4,
  },
);

const expanded = ref(false);

const allEntries = computed(() => publicResumeEntries(props.resume));
const visibleEntries = computed(() => {
  if (!props.compact || expanded.value) return allEntries.value;
  return allEntries.value.slice(0, props.maxCollapsed);
});
const hasMore = computed(() => props.compact && allEntries.value.length > props.maxCollapsed);
</script>

<template>
  <div class="public-resume-view" :class="{ 'is-compact': compact && !expanded }">
    <el-empty
      v-if="!allEntries.length"
      description="暂无公开简历字段"
      :image-size="52"
    />
    <dl v-else class="resume-entry-list">
      <div v-for="entry in visibleEntries" :key="entry.key" class="resume-entry">
        <dt class="resume-entry-label">{{ entry.label }}</dt>
        <dd class="resume-entry-body">
          <div v-if="entry.kind === 'tags'" class="resume-tags">
            <el-tag
              v-for="(tag, idx) in entry.items"
              :key="`${entry.key}-${idx}`"
              size="small"
              effect="plain"
              class="resume-skill-tag"
            >
              {{ tag }}
            </el-tag>
          </div>
          <ul v-else-if="entry.kind === 'list'" class="resume-item-list">
            <li v-for="(line, idx) in entry.items" :key="`${entry.key}-line-${idx}`">{{ line }}</li>
          </ul>
          <p v-else class="resume-text">{{ entry.text }}</p>
        </dd>
      </div>
    </dl>
    <el-button
      v-if="hasMore"
      link
      type="primary"
      size="small"
      class="resume-expand-btn"
      @click="expanded = !expanded"
    >
      {{ expanded ? '收起部分内容' : `展开其余 ${allEntries.length - maxCollapsed} 项公开信息` }}
    </el-button>
  </div>
</template>

<style scoped>
.public-resume-view {
  min-width: 0;
}

.resume-entry-list {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 11px;
}

.resume-entry {
  padding-bottom: 10px;
  border-bottom: 1px dashed var(--zpy-line);
}

.resume-entry:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.resume-entry-label {
  margin-bottom: 4px;
  font-size: 12px;
  font-weight: 500;
  color: var(--zpy-ink-3);
}

.resume-entry-body {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

.resume-text {
  margin: 0;
  white-space: pre-wrap;
}

.resume-item-list {
  margin: 0;
  padding-left: 16px;
}

.resume-item-list li {
  margin-bottom: 4px;
}

.resume-item-list li:last-child {
  margin-bottom: 0;
}

.is-compact .resume-text {
  display: -webkit-box;
  -webkit-line-clamp: 4;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.resume-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.resume-skill-tag {
  max-width: 100%;
}

.resume-expand-btn {
  margin-top: 8px;
}
</style>
