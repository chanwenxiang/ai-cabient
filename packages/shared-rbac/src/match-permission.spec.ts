/**
 * npx tsx packages/shared-rbac/src/match-permission.spec.ts
 */
import {
  matchPermission,
  matchPermissionOrUnconstrained,
  merchantPackForPerm,
  permissionRealm,
  OPS_ADMIN_PERM
} from './index.ts';

function assert(cond: unknown, msg: string) {
  if (!cond) throw new Error(msg);
}

// 高危 22：空/空白/缺省权限码 fail-closed，超管也不短路
assert(matchPermission([], undefined) === false, 'empty code => false');
assert(matchPermission([], '') === false, 'blank code => false');
assert(matchPermission(['ops:admin'], '   ') === false, 'ops:admin blank code => false');
assert(matchPermission(null, null) === false, 'null code => false');
// 无约束语义只能显式 opt-in
assert(matchPermissionOrUnconstrained([], undefined) === true, 'unconstrained opt-in');
assert(
  matchPermissionOrUnconstrained([], 'ops:order:list') === false,
  'unconstrained still checks declared code'
);
assert(matchPermission([OPS_ADMIN_PERM], 'ops:order:list') === true, 'ops:admin short-circuit');
assert(
  matchPermission([OPS_ADMIN_PERM], 'merchant:orders:list') === false,
  'ops:admin must not cross merchant realm'
);
assert(matchPermission(['ops:order:list'], 'ops:order:list') === true, 'exact');
assert(matchPermission(['ops:rbac:role:*'], 'ops:rbac:role:add') === true, 'segment wildcard');
assert(matchPermission(['ops:rbac:*'], 'ops:rbac:role:add') === true, 'parent wildcard');
assert(matchPermission(['ops:order:list'], 'ops:order:refund') === false, 'no match');
assert(
  matchPermission(['merchant:replenishment:*'], 'merchant:replenishment:view') === true,
  'merchant wildcard'
);

assert(permissionRealm('ops:dashboard:view') === 'ops', 'ops realm');
assert(permissionRealm('merchant:orders:list') === 'merchant', 'merchant realm');
assert(permissionRealm('foo:bar') === null, 'unknown realm');
// 中危 51：未知域/写错码 fail-closed，超管与精确命中都不放行
assert(matchPermission([OPS_ADMIN_PERM], 'foo:bar') === false, 'ops:admin unknown realm');
assert(matchPermission([OPS_ADMIN_PERM], 'opss:order:list') === false, 'ops:admin typo realm');
assert(matchPermission(['foo:bar'], 'foo:bar') === false, 'exact unknown realm');
assert(matchPermission(['ops:*'], 'merchant:orders:list') === false, 'ops wildcard no cross');

assert(merchantPackForPerm('merchant:devices:list') === 'field', 'field pack');
assert(merchantPackForPerm('merchant:wallet:view') === 'biz', 'biz pack');
assert(merchantPackForPerm('merchant:users:list') === 'team', 'team pack');
assert(merchantPackForPerm('merchant:portal:access') === null, 'pack-agnostic');
assert(merchantPackForPerm('merchant:nav:biz') === null, 'nav pack-agnostic');

console.log('match-permission.spec: ok');
