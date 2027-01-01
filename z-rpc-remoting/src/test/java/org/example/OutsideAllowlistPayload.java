package org.example;

import java.io.Serializable;

/** 测试用：不在默认反序列化白名单包内的可序列化类。 */
public class OutsideAllowlistPayload implements Serializable {
    private static final long serialVersionUID = 1L;
    public String value = "x";
}
