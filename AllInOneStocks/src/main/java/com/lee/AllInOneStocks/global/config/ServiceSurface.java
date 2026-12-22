package com.lee.AllInOneStocks.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ServiceSurface {
    public enum Mode { PAPER, DEMO }

    private final Mode mode;

    public ServiceSurface(@Value("${service.surface:PAPER}") Mode mode) {
        this.mode = mode;
    }

    public Mode mode() { return mode; }
    public boolean demo() { return mode == Mode.DEMO; }
}
