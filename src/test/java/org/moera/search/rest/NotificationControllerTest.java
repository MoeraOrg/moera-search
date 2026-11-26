package org.moera.search.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.NotificationPacket;
import org.moera.lib.node.types.notifications.NotificationType;
import org.moera.lib.node.types.notifications.SearchContentUpdatedNotification;
import org.moera.lib.node.types.validate.ValidationFailure;
import org.moera.search.api.NamingCache;
import org.moera.search.rest.notification.NotificationRouter;
import org.moera.search.rest.notification.processor.SearchProcessor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.HandlerMethod;

class NotificationControllerTest {

    @ParameterizedTest
    @ValueSource(strings = {"sender_invalid", "_"})
    void invalidSenderNameFailsBeforeStartingTheSigningKeyLookup(String senderName) throws NoSuchMethodException {
        var type = NotificationType.SEARCH_CONTENT_UPDATED;
        var router = mock(NotificationRouter.class);
        when(router.getHandler(type)).thenReturn(new HandlerMethod(
            new SearchProcessor(), "searchContentUpdated", SearchContentUpdatedNotification.class
        ));
        var namingCache = new NamingCache();
        TaskExecutor executor = task -> fail("Invalid sender name scheduled a naming lookup");
        ReflectionTestUtils.setField(namingCache, "taskExecutor", executor);

        var controller = new NotificationController();
        ReflectionTestUtils.setField(controller, "notificationRouter", router);
        ReflectionTestUtils.setField(controller, "namingCache", namingCache);
        var packet = new NotificationPacket();
        packet.setId("packet-id");
        packet.setNodeName(senderName);
        packet.setCreatedAt(Instant.now().getEpochSecond());
        packet.setType(type.getValue());
        packet.setNotification("{}");

        assertThatThrownBy(() -> controller.post(packet))
            .isInstanceOfSatisfying(ValidationFailure.class,
                failure -> assertThat(failure.getErrorCode()).isEqualTo("invalid-syntax"));
    }

}
