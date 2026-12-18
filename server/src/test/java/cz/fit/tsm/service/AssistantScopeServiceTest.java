package cz.fit.tsm.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import cz.fit.tsm.model.Course;
import cz.fit.tsm.model.CourseAssistant;
import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.CourseAssistantRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.security.UserPrincipal;

@ExtendWith(MockitoExtension.class)
class AssistantScopeServiceTest {

 @Mock
 private CourseRepository courseRepository;

 @Mock
 private CourseAssistantRepository courseAssistantRepository;

 private AssistantScopeService service;

 @BeforeEach
 void setUp() {
 service = new AssistantScopeService(courseRepository, courseAssistantRepository);
 }

 // --- TA tests ---

 @Test
 void ta_readableCourseIds_returnsAssignedCourseIds() {
 UUID taId = UUID.randomUUID();
 UUID courseX = UUID.randomUUID();
 UUID courseY = UUID.randomUUID();

 UserPrincipal ta = mock(UserPrincipal.class);
 when(ta.getRole()).thenReturn(UserRole.TA);
 when(ta.getId()).thenReturn(taId);

 CourseAssistant caX = new CourseAssistant(courseX, taId);
 CourseAssistant caY = new CourseAssistant(courseY, taId);
 when(courseAssistantRepository.findAllByAssistantId(taId)).thenReturn(List.of(caX, caY));

 List<UUID> ids = service.readableCourseIds(ta);

 assertTrue(ids.contains(courseX));
 assertTrue(ids.contains(courseY));
 assertEquals(2, ids.size());
 }

 @Test
 void ta_canRead_assignedCourse_returnsTrue() {
 UUID taId = UUID.randomUUID();
 UUID courseX = UUID.randomUUID();

 UserPrincipal ta = mock(UserPrincipal.class);
 when(ta.getRole()).thenReturn(UserRole.TA);
 when(ta.getId()).thenReturn(taId);

 when(courseAssistantRepository.existsByCourseIdAndAssistantId(courseX, taId)).thenReturn(true);

 assertTrue(service.canRead(ta, courseX));
 }

 @Test
 void ta_canRead_unassignedCourse_returnsFalse() {
 UUID taId = UUID.randomUUID();
 UUID courseX = UUID.randomUUID();
 UUID courseY = UUID.randomUUID();

 UserPrincipal ta = mock(UserPrincipal.class);
 when(ta.getRole()).thenReturn(UserRole.TA);
 when(ta.getId()).thenReturn(taId);

 when(courseAssistantRepository.existsByCourseIdAndAssistantId(courseX, taId)).thenReturn(true);
 when(courseAssistantRepository.existsByCourseIdAndAssistantId(courseY, taId)).thenReturn(false);

 assertTrue(service.canRead(ta, courseX));
 assertFalse(service.canRead(ta, courseY));
 }

 // --- TEACHER tests ---

 @Test
 void teacher_readableCourseIds_returnsNonArchivedCourseIds() {
 UUID teacherId = UUID.randomUUID();
 UUID courseA = UUID.randomUUID();
 UUID courseB = UUID.randomUUID();

 UserPrincipal teacher = mock(UserPrincipal.class);
 when(teacher.getRole()).thenReturn(UserRole.TEACHER);
 when(teacher.getId()).thenReturn(teacherId);

 Course cA = mock(Course.class);
 when(cA.getId()).thenReturn(courseA);
 Course cB = mock(Course.class);
 when(cB.getId()).thenReturn(courseB);
 when(courseRepository.findByTeacherIdAndArchivedAtIsNullOrderByNameAsc(teacherId))
 .thenReturn(List.of(cA, cB));

 List<UUID> ids = service.readableCourseIds(teacher);

 assertEquals(List.of(courseA, courseB), ids);
 }

 @Test
 void teacher_canRead_ownedCourse_returnsTrue() {
 UUID teacherId = UUID.randomUUID();
 UUID courseX = UUID.randomUUID();

 UserPrincipal teacher = mock(UserPrincipal.class);
 when(teacher.getRole()).thenReturn(UserRole.TEACHER);
 when(teacher.getId()).thenReturn(teacherId);

 Course course = mock(Course.class);
 when(courseRepository.findByIdAndTeacherId(courseX, teacherId)).thenReturn(Optional.of(course));

 assertTrue(service.canRead(teacher, courseX));
 }

 @Test
 void teacher_canRead_notOwnedCourse_returnsFalse() {
 UUID teacherId = UUID.randomUUID();
 UUID courseY = UUID.randomUUID();

 UserPrincipal teacher = mock(UserPrincipal.class);
 when(teacher.getRole()).thenReturn(UserRole.TEACHER);
 when(teacher.getId()).thenReturn(teacherId);

 when(courseRepository.findByIdAndTeacherId(courseY, teacherId)).thenReturn(Optional.empty());

 assertFalse(service.canRead(teacher, courseY));
 }

 // --- STUDENT / ADMIN tests ---

 @Test
 void student_readableCourseIds_returnsEmpty() {
 UserPrincipal student = mock(UserPrincipal.class);
 when(student.getRole()).thenReturn(UserRole.STUDENT);

 List<UUID> ids = service.readableCourseIds(student);

 assertTrue(ids.isEmpty());
 }

 @Test
 void student_canRead_returnsFalse() {
 UserPrincipal student = mock(UserPrincipal.class);
 when(student.getRole()).thenReturn(UserRole.STUDENT);

 assertFalse(service.canRead(student, UUID.randomUUID()));
 }

 @Test
 void admin_readableCourseIds_returnsEmpty() {
 UserPrincipal admin = mock(UserPrincipal.class);
 when(admin.getRole()).thenReturn(UserRole.ADMIN);

 List<UUID> ids = service.readableCourseIds(admin);

 assertTrue(ids.isEmpty());
 }

 @Test
 void admin_canRead_returnsFalse() {
 UserPrincipal admin = mock(UserPrincipal.class);
 when(admin.getRole()).thenReturn(UserRole.ADMIN);

 assertFalse(service.canRead(admin, UUID.randomUUID()));
 }
}
