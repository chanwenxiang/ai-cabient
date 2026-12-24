import { computed, ref } from 'vue';

export interface TableSelectionOptions<T> {
  /**
   * B11 跨页保留勾选（默认关 = 既有单页行为：selection-change 即全量替换）。
   * 开启后 selection-change 只更新**当前页**的勾选状态，其余页已选保留；
   * 配合 el-table-column 的 reserve-selection 与 useCrudTable 的 load 不清选。
   */
  reserve?: boolean;
  /** 当前页行（reserve 模式下用于区分「本页取消」与「别页保留」） */
  getPageRows?: () => T[];
}

/** Shared table checkbox selection for export (and batch actions). */
export function useTableSelection<T>(
  getRowKey: (row: T) => string | number,
  options: TableSelectionOptions<T> = {}
) {
  const selectedKeys = ref<Array<string | number>>([]);
  /** 跨页已选行快照（key 字符串 → 行）：批量动作要拿到别页的行，不能只靠当前页过滤 */
  const selectedRowsByKey = new Map<string, T>();
  const selectedRows = computed<T[]>(() =>
    selectedKeys.value
      .map((k) => selectedRowsByKey.get(String(k)))
      .filter((r): r is T => r != null)
  );

  function validKeys(rows: T[]): Array<string | number> {
    return rows.map((r) => getRowKey(r)).filter((k) => k != null && k !== '');
  }

  function onSelectionChange(rows: T[]) {
    if (!options.reserve) {
      selectedKeys.value = validKeys(rows);
      selectedRowsByKey.clear();
      for (const row of rows) {
        const key = getRowKey(row);
        if (key != null && key !== '') selectedRowsByKey.set(String(key), row);
      }
      return;
    }
    const pageKeys = new Set(validKeys(options.getPageRows?.() ?? []).map(String));
    const nowSelected = validKeys(rows);
    const nowSet = new Set(nowSelected.map(String));
    // 本页未再勾中的行从快照移除；别页行保留
    for (const key of pageKeys) {
      if (!nowSet.has(key)) selectedRowsByKey.delete(key);
    }
    for (const row of rows) {
      const key = getRowKey(row);
      if (key != null && key !== '') selectedRowsByKey.set(String(key), row);
    }
    const retained = selectedKeys.value.filter((k) => !pageKeys.has(String(k)));
    const merged: Array<string | number> = [...retained];
    const seen = new Set(merged.map(String));
    for (const key of nowSelected) {
      if (!seen.has(String(key))) {
        seen.add(String(key));
        merged.push(key);
      }
    }
    selectedKeys.value = merged;
  }

  /** 按筛选全选时整批写入（已拉全的筛选结果行） */
  function selectRows(rows: T[]) {
    selectedRowsByKey.clear();
    for (const row of rows) {
      const key = getRowKey(row);
      if (key != null && key !== '') selectedRowsByKey.set(String(key), row);
    }
    selectedKeys.value = [...selectedRowsByKey.keys()].map((k) => {
      const row = selectedRowsByKey.get(k) as T;
      return getRowKey(row);
    });
  }

  function pickSelected(all: T[]): T[] {
    if (!selectedKeys.value.length) return all;
    if (options.reserve && selectedRows.value.length) {
      // 跨页：优先返回快照全集；当前页新数据覆盖同 key 快照（避免拿旧行做批量）
      const fresh = new Map(all.map((r) => [String(getRowKey(r)), r]));
      return selectedRows.value.map((r) => fresh.get(String(getRowKey(r))) ?? r);
    }
    const set = new Set(selectedKeys.value.map(String));
    return all.filter((r) => set.has(String(getRowKey(r))));
  }

  const exportButtonLabel = computed(() =>
    selectedKeys.value.length ? `导出选中 (${selectedKeys.value.length})` : '导出'
  );

  function clearSelection() {
    selectedKeys.value = [];
    selectedRowsByKey.clear();
  }

  return {
    selectedKeys,
    selectedRows,
    onSelectionChange,
    selectRows,
    pickSelected,
    exportButtonLabel,
    clearSelection
  };
}
