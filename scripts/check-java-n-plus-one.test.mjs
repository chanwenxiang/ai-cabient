// check-java-n-plus-one.test.mjs — wiring coverage 壳
// import 主脚本即触发一次实际扫描（0 hit 时 main() 不 exit，继续到下一行）。
import {} from './check-java-n-plus-one.mjs';
console.log('[wiring] check-java-n-plus-one.test.mjs loaded OK');
