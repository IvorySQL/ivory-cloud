/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.highgo.platform.apiserver.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.highgo.cloud.enums.InstanceStatus;
import com.highgo.cloud.enums.OperationStatus;
import com.highgo.platform.apiserver.model.dto.InstanceDTO;
import com.highgo.platform.apiserver.model.po.ConfigChangeHistoryPO;
import com.highgo.platform.apiserver.model.po.ConfigChangeParamPO;
import com.highgo.platform.apiserver.model.po.ConfigInstanceParamPO;
import com.highgo.platform.apiserver.model.vo.request.ConfigChangeParamVO;
import com.highgo.platform.apiserver.model.vo.request.ModifyConfigChangeVO;
import com.highgo.platform.apiserver.repository.ConfigChangeHistoryRepository;
import com.highgo.platform.apiserver.repository.ConfigChangeParamRepository;
import com.highgo.platform.apiserver.repository.ConfigInstanceParamRepository;
import com.highgo.platform.apiserver.repository.InstanceRepository;
import com.highgo.platform.apiserver.service.InstanceService;
import com.highgo.platform.exception.InstanceException;
import com.highgo.platform.operator.service.CrService;

@ExtendWith(MockitoExtension.class)
class ConfigServiceImplTest {
    private static final String INSTANCE_ID = "instance-1";
    private static final String HISTORY_ID = "change-1";

    @Mock
    private InstanceService instanceService;
    @Mock
    private ConfigInstanceParamRepository instanceParameters;
    @Mock
    private ConfigChangeHistoryRepository history;
    @Mock
    private ConfigChangeParamRepository changes;
    @Mock
    private InstanceRepository instances;
    @Mock
    private CrService operator;
    @Captor
    private ArgumentCaptor<ConfigChangeHistoryPO> historyRecord;
    @Captor
    private ArgumentCaptor<List<ConfigChangeParamPO>> parameterRecords;
    @InjectMocks
    private ConfigServiceImpl service;

    private InstanceDTO instance;

    @BeforeEach
    void setUp() {
        instance = new InstanceDTO();
        instance.setId(INSTANCE_ID);
        instance.setStatus(InstanceStatus.RUNNING);
        when(instanceService.beforeOperateInstance(INSTANCE_ID)).thenReturn(instance);

        ConfigInstanceParamPO existing = new ConfigInstanceParamPO();
        existing.setName("max_connections");
        existing.setValue("100");
        when(instanceParameters.listByInstanceId(INSTANCE_ID)).thenReturn(Collections.singletonList(existing));

        // Simulate the generated ID even if the service attempts an unexpected save.
        lenient().when(history.save(any(ConfigChangeHistoryPO.class))).thenAnswer(invocation -> {
            ConfigChangeHistoryPO saved = invocation.getArgument(0);
            saved.setId(HISTORY_ID);
            return saved;
        });
    }

    @Test
    void unchangedParameterLeavesNoPendingHistory() {
        ModifyConfigChangeVO request = request("100");

        InstanceException exception = assertThrows(InstanceException.class,
                () -> service.modifyParameters(INSTANCE_ID, request));

        assertEquals("instance.no_change", exception.getMessage());
        verifyNoInteractions(history, changes, instances, operator);
        assertEquals(InstanceStatus.RUNNING, instance.getStatus());
    }

    @Test
    void realChangeSharesTheSavedHistoryIdBeforeApplying() {
        ModifyConfigChangeVO request = request("150");
        when(request.getDescription()).thenReturn("increase connection limit");

        service.modifyParameters(INSTANCE_ID, request);

        InOrder order = inOrder(history, changes, instances, operator);
        order.verify(history).save(historyRecord.capture());
        order.verify(changes).saveAll(parameterRecords.capture());
        order.verify(instances).save(any());
        order.verify(operator).applyConfigParam(instance);
        assertEquals(INSTANCE_ID, historyRecord.getValue().getInstanceId());
        assertEquals("increase connection limit", historyRecord.getValue().getDescription());
        assertEquals(OperationStatus.PROCESSING, historyRecord.getValue().getStatus());
        assertEquals(HISTORY_ID, instance.getConfigChangeHistoryId());
        assertEquals(InstanceStatus.CONFIG_CHANGING, instance.getStatus());
        assertEquals(1, parameterRecords.getValue().size());
        ConfigChangeParamPO change = parameterRecords.getValue().get(0);
        assertEquals(HISTORY_ID, change.getConfigChangeHistoryId());
        assertEquals("max_connections", change.getParamName());
        assertEquals("100", change.getSourceValue());
        assertEquals("150", change.getTargetValue());
        assertEquals("150", instance.getConfigInstanceParamDTOS().get(0).getValue());
    }

    private static ModifyConfigChangeVO request(String value) {
        ConfigChangeParamVO parameter = new ConfigChangeParamVO();
        parameter.setParamName("max_connections");
        parameter.setTargetValue(value);
        ModifyConfigChangeVO request = mock(ModifyConfigChangeVO.class);
        when(request.getParams()).thenReturn(Collections.singletonList(parameter));
        return request;
    }
}
