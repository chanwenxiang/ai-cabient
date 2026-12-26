/**
 * 补货任务转派入口可见性（第9轮残留）：与后端 ReplenishmentService.isFulfillableStatus
 * 同口径——仅开放状态（PENDING / IN_PROGRESS / 历史 PLANNED）可转派，终态不显示入口。
 * 后端仍做状态/范围/目标全量校验，前端判定只决定按钮显隐。
 */
export function canReassignReplenishmentTask(status?: string | null): boolean {
  return ['PENDING', 'IN_PROGRESS', 'PLANNED'].includes(String(status || ''));
}
