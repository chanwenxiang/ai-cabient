const ops = '/api/v2' + '/ops/admin';

export const SettlementPayeeEndpoints = {
  list: (query?: URLSearchParams | string) => {
    if (query == null || query === '') return `${ops}/settlement-payees`;
    const qs = typeof query === 'string' ? query : query.toString();
    return `${ops}/settlement-payees?${qs}`;
  },
  detail: (payeeId: string | number) =>
    `${ops}/settlement-payees/${encodeURIComponent(String(payeeId))}`,
  accounts: (payeeId: string | number) =>
    `${ops}/settlement-payees/${encodeURIComponent(String(payeeId))}/accounts`,
  accountDefault: (payeeId: string | number, accountId: string | number) =>
    `${ops}/settlement-payees/${encodeURIComponent(String(payeeId))}/accounts/${encodeURIComponent(String(accountId))}/default`,
  accountDisable: (payeeId: string | number, accountId: string | number) =>
    `${ops}/settlement-payees/${encodeURIComponent(String(payeeId))}/accounts/${encodeURIComponent(String(accountId))}/disable`
};
