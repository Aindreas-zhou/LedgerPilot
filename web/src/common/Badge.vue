<script setup lang="ts">
import { label } from './format'
defineProps<{ value: string }>()
</script>
<template>
  <span class="badge" :class="value"><i></i>{{ label(value) }}</span>
</template>
