package com.zhipinyuntu.talent.inventory.core.parser;

public class InventoryParseException extends RuntimeException {

    private final int code;

    public InventoryParseException(int code, String message) {
        super(message);
        this.code = code;
    }

    public InventoryParseException(int code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public int code() {
        return code;
    }
}
