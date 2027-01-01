package com.zifang.z.rpc.serialize;

import com.zifang.z.rpc.common.RpcException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InvalidClassException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaSerializationAllowlistTest {

    private final JavaSerialization ser = new JavaSerialization();

    @Test
    @DisplayName("白名单内类正常往返")
    void allowsOwnPackage() {
        TestPayload p = new TestPayload();
        p.setName("ok");
        p.setCount(7);
        TestPayload back = ser.deserialize(ser.serialize(p), TestPayload.class);
        assertEquals(p, back);
    }

    @Test
    @DisplayName("默认白名单外类在反序列化时被拒绝")
    void rejectsOutsideAllowlist() {
        byte[] bytes = ser.serialize(new org.example.OutsideAllowlistPayload());
        RpcException ex = assertThrows(RpcException.class, () -> ser.deserialize(bytes, Object.class));
        assertTrue(ex.getCause() instanceof InvalidClassException, "cause=" + ex.getCause());
        assertTrue(ex.getCause().getMessage().contains("not allowed"), ex.getCause().getMessage());
    }
}
