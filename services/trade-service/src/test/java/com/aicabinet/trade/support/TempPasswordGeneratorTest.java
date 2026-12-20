package com.aicabinet.trade.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 首登临时密码生成器：必须满足 PasswordPolicy，且每号随机、不复用固定串。 */
class TempPasswordGeneratorTest {

    @Test
    void generated_satisfiesPasswordPolicy() {
        for (int i = 0; i < 500; i++) {
            String pwd = TempPasswordGenerator.generate();
            assertEquals(10, pwd.length());
            // 不抛异常即满足「6-64 且同时含字母与数字」
            assertDoesNotThrow(() -> PasswordPolicy.validate(pwd));
            assertTrue(pwd.matches(".*[A-Za-z].*"), "缺字母: " + pwd);
            assertTrue(pwd.matches(".*\\d.*"), "缺数字: " + pwd);
        }
    }

    @Test
    void generated_isNotFixedAcrossCalls() {
        String a = TempPasswordGenerator.generate();
        String b = TempPasswordGenerator.generate();
        assertNotEquals(a, b, "临时密码不应是固定串（固定默认口令会被批量接管）");
    }
}
