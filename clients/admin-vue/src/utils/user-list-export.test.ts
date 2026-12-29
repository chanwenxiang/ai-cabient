import { describe, expect, it } from 'vitest';
import { USER_LIST_EXPORT_HEADERS } from './user-list-export';

describe('用户余额导出列序', () => {
  it('与列表列序逐列一致（会员等级/积分/黑名单在注册时间之前）', () => {
    expect([...USER_LIST_EXPORT_HEADERS]).toEqual([
      '用户ID',
      '姓名',
      '昵称',
      '手机号(脱敏)',
      '角色',
      '余额',
      '实名',
      '会员等级',
      '积分',
      '黑名单',
      '注册时间'
    ]);
  });
});
