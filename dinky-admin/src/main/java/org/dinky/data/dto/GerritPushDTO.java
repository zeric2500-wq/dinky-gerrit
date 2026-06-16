/*
 *
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 */

package org.dinky.data.dto;

import javax.validation.constraints.NotNull;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import lombok.Getter;
import lombok.Setter;

/**
 * Gerrit push request.
 */
@Getter
@Setter
@ApiModel(value = "GerritPushDTO", description = "DTO for pushing Git project changes to Gerrit")
public class GerritPushDTO {

    @ApiModelProperty(value = "Git Project ID", dataType = "Integer", example = "1", required = true)
    @NotNull(message = "Project id cannot be null")
    private Integer id;

    @ApiModelProperty(value = "Commit Message", dataType = "String", example = "Update udf project")
    private String commitMessage;

    @ApiModelProperty(value = "Gerrit Topic", dataType = "String", example = "dinky-auto-upload")
    private String topic;
}
