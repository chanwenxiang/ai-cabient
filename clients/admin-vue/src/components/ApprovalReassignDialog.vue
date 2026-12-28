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
        <!-- 列表只拉前 200 人：超限时目标人可能不在下拉里，必须给手输兜底 -->
        <template v-if="operatorsTruncated">
          <p class="reassign-hint">
            运营账号共 {{ operatorsTotal }} 人，下拉仅显示前 200 人；找不到目标人时可直接输入用户ID
          </p>
          <el-input
            v-model="manualUserId"
            placeholder="或输入目标用户ID（优先于下拉选择）"
            clearable
          />
        </template>
      </el-form-item>
      <el-form-item label="转派原因" required>
        <el-input
          v-model="reason"
          type="textarea"
          :rows="3"
          maxlength="200"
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
import { computed, ref, watch } from 'vue';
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

const OPERATORS_PAGE_SIZE = 200;
const operators = ref<OperatorOption[]>([]);
const operatorsTotal = ref(0);
const operatorsTruncated = computed(() => operatorsTotal.value > OPERATORS_PAGE_SIZE);
const loadingOperators = ref(false);
const toUserId = ref<number | null>(null);
const manualUserId = ref('');
const reason = ref('');
const submitting = ref(false);

function operatorLabel(op: OperatorOption): string {
  const parts = [op.name || '用户 ' + op.userId];
  if (op.phoneNumber) {
    const phone = String(op.phoneNumber);
    parts.push(phone.length >= 7 ? phone.slice(0, 3) + '****' + phone.slice(-4) : '****');
  }
  if (op.roleNames?.length) parts.push(op.roleNames.join('、'));
  return parts.join(' · ');
}

async function loadOperators() {
  loadingOperators.value = true;
  try {
    const data = await api.request<ListPageLike<OperatorOption>>(
      AdminEndpoints.rbacOperatorsPage(0, OPERATORS_PAGE_SIZE),
      'GET'
    );
    const page = normalizeListPage(data);
    operatorsTotal.value = page.total;
    operators.value = page.items.filter(
      (op) => op?.userId != null && (op.status == null || op.status === 'ACTIVE')
    );
  } catch {
    // 无运营账号列表权限等场景：留空走手输用户ID兜底，转派本身由后端校验超管
    operators.value = [];
    operatorsTotal.value = 0;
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
  // 手输 ID 优先（截断兜底）；无手输时用下拉选择
  const rawTarget = manualUserId.value.trim() || toUserId.value;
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
.reassign-hint {
  margin: var(--space-2) 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}
</style>
