package com.aron.studio.controller;

import com.aron.studio.data.Response;
import com.aron.studio.data.dto.flink.DeployScriptDTO;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FlinkControllerTest {

    @BeforeEach
    void setUp() {
    }

    @AfterEach
    void tearDown() {
    }

    @Test
    void deployScriptLocal() throws Exception {
        String yaml = FileUtils.readFileToString(new File("src/main/resources/flink/config/local/config.yaml"), "UTF-8");
        // String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/flink.sql"), "UTF-8");
        String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/create_table_as_select.sql"), "UTF-8");

        FlinkController controller = new FlinkController();
        DeployScriptDTO deployScriptDTO = new DeployScriptDTO();
        deployScriptDTO.setScript(script);
        deployScriptDTO.setConfigYaml(yaml);
        deployScriptDTO.setExecutionConfig(Map.of(
                "rest.bind-port", "8081",
                "rest.bind-address", "0.0.0.0",
                "taskmanager.log.path", "logs/studio.log",
                "web.log.path", "logs/studio.log"));

        Response<Map<String, String>> response = controller.deployScriptLocal(deployScriptDTO);
        System.out.println(response);

        Thread.sleep(Long.MAX_VALUE);
    }

    @Test
    void grammarCheck() throws Exception {
        String yaml = FileUtils.readFileToString(new File("src/main/resources/flink/config/local/config.yaml"), "UTF-8");
        String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/flink.sql"), "UTF-8");
        // String script = FileUtils.readFileToString(new File("src/main/resources/flink/sql/create_table_as_select.sql"), "UTF-8");

        FlinkController controller = new FlinkController();
        DeployScriptDTO deployScriptDTO = new DeployScriptDTO();
        deployScriptDTO.setScript(script);
        deployScriptDTO.setConfigYaml(yaml);
        deployScriptDTO.setExecutionConfig(Map.of(
                "rest.bind-port", "8081",
                "rest.bind-address", "0.0.0.0",
                "taskmanager.log.path", "logs/studio.log",
                "web.log.path", "logs/studio.log"));

        Response<Map<String, String>> response = controller.grammarCheck(deployScriptDTO);
        System.out.println(response);

        Thread.sleep(Long.MAX_VALUE);
    }

}