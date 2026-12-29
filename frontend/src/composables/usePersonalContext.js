// The server owns the trusted personal context. This classifier only prevents
// insecure local fallback from answering a user-specific question during an outage.
export function looksPersonal(question) {
  return /我的|我卖|我买|我发布|我求购|我下过|我在售|我有|我出|自己的|本人|我订单|我的账号|我付款|我花|我收入|我退/.test(question || '')
}
