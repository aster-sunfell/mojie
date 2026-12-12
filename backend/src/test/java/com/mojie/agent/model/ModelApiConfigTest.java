package com.mojie.agent.model;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelApiConfigTest {
    @Test void providerMatchingIsExactAndSeparatesChinaFromGlobal() {
        assertEquals("siliconflow-cn", new ModelApiConfig(ModelApiConfig.MESSAGES,
                "https://api.siliconflow.cn", "key", "model").provider());
        assertEquals("siliconflow", new ModelApiConfig(ModelApiConfig.MESSAGES,
                "https://api.siliconflow.com", "key", "model").provider());
        for (String origin : new String[]{"https://api.siliconflow.cn.example", "http://api.siliconflow.cn",
                "https://api.siliconflow.cn:9000", "https://proxy.example"})
            assertEquals("custom", new ModelApiConfig(ModelApiConfig.MESSAGES, origin, "key", "model").provider());
    }

    @Test void providerOriginsAreNormalizedAndSecretsAreRedacted() {
        assertEquals("https://api.example", ModelApiConfig.normalizeBaseUrl("https://api.example/"));
        assertThrows(IllegalArgumentException.class, () -> ModelApiConfig.normalizeBaseUrl("https://api.example/v1"));
        assertFalse(new ModelApiConfig(ModelApiConfig.MESSAGES, "https://api.example", "secret", "model")
                .toString().contains("secret"));
    }
}
