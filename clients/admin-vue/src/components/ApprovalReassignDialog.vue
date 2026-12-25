<template>
  <el-dialog
    :model-value="modelValue"
    title="转派审批待办"
    width="480px"
    append-to-body
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <p v-if="taskTitle" class="reassign-subject">{{ taskTitle }}</p>
    <el-form label-width="auto">
      <el-form-item label="转派给" required>
        <el-select
          v-if="operators.length"
          v-model="toUserId"
          filterable
          clearable
          :loading="loadingOperators"
          placeholder="选择处理人（运营账号）"
          style="width: 100%"
        >
          <el-option
            v-for="op in operators"
            :key="op.userId"
            :label="operatorLabel(op)"
            :value="op.userId"
          />
        </el-select>
        <!-- 运营用户列表拉不到/为空时兜底手输用户ID，不让转派入口变死路 -->
        <el-input
          v-else
          v-model="manualUserId"
          :disabled="loadingOperators"
          placeholder="输入目标用户ID"
          clearable
        />
      </el-form-item>
      <el-form-item label="转派原因" required>
        <el-input
          v-model="reason"
          type="textarea"
          :rows="3"
          maxlength="500"
          show-word-limit
          placeholder="请填写转派原因，将记入审批记录"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">确认转派</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { normalizeListPage, type ListPageLike } from '@/utils/normalize-list-page';

type OperatorOption = {
  userId: number;
  name?: string;
  phoneNumber?: string;
  status?: string;
  roleNames?: string[];
};

const props = defineProps<{
  modelValue: boolean;
  taskId: number | null;
  taskTitle?: string;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  done: [];
}>();

const operators = ref<OperatorOption[]>([]);
const loadingOperators = ref(false);
const toUserId = ref<number | null>(null);
const manualUserId = ref('');
const reason = ref('');
const submitting = ref(false);

function operatorLabel(op: OperatorOption): string {
  const parts = [op.name || `用户 ${op.userId}`];
  if (op.phoneNumber) parts.push(op.phoneNumber);
  if (op.roleNames?.length) parts.push(op.roleNames.join('、'));
  return parts.join(' · ');
}

async function loadOperators() {
  loadingOperators.value = true;
  try {
    const data = await api.request<ListPageLike<OperatorOption>>(
      AdminEndpoints.rbacOperatorsPage(0, 200),
      'GET'
    );
    operators.value = normalizeListPage(data).items.filter(
      (op) => op?.userId != null && op.status !== 'INACTIVE'
    );
  } catch {
    // 无运营账号列表权限等场景：留空走手输用户ID兜底，转派本身由后端校验超管
    operators.value = [];
  } finally {
    loadingOperators.value = false;
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return;
    toUserId.value = null;
    manualUserId.value = '';
    reason.value = '';
    void loadOperators();
  }
);

async function submit() {
  if (props.taskId == null) return;
  const rawTarget = operators.value.length ? toUserId.value : manualUserId.value.trim();
  if (rawTarget == null || rawTarget === '') {
    ElMessage.warning(operators.value.length ? '请选择转派处理人' : '请输入目标用户ID');
    return;
  }
  const trimmedReason = reason.value.trim();
  if (!trimmedReason) {
    ElMessage.warning('转派原因必填');
    return;
  }
  // 运营账号 userId 为数字；手输纯数字同样按数字传，非数字原样交后端校验
  const target =
    typeof rawTarget === 'string' && /^\d+$/.test(rawTarget) ? Number(rawTarget) : rawTarget;
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.approvalsTaskReassign(props.taskId), 'POST', {
      toUserId: target,
      reason: trimmedReason
    });
    const targetName = operators.value.find((op) => op.userId === target)?.name;
    ElMessage.success(targetName ? `已转派给${targetName}` : '已转派');
    emit('update:modelValue', false);
    emit('done');
  } catch (e) {
    ElMessage.error(errorMessage(e, '转派失败'));
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.reassign-subject {
  margin: 0 0 var(--space-3);
  font-weight: 600;
  word-break: break-word;
}
</style>
