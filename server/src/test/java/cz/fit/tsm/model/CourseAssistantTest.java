package cz.fit.tsm.model;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CourseAssistantTest {

    @Test
    void taEnumExists() {
        assertEquals(UserRole.TA, UserRole.valueOf("TA"));
    }

    @Test
    void constructor_roundTripsGetters() {
        UUID courseId = UUID.randomUUID();
        UUID assistantId = UUID.randomUUID();

        CourseAssistant ca = new CourseAssistant(courseId, assistantId);

        assertEquals(courseId, ca.getCourseId());
        assertEquals(assistantId, ca.getAssistantId());
    }
}
