package com.aron.studio.data.dto.flink;

import lombok.Data;

import java.util.Map;

@Data
public class DeployScriptDTO {

    private String script;
    private String configYaml;
    private Map<String, String> executionConfig;
}
