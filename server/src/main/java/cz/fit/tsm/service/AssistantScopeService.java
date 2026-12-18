package cz.fit.tsm.service;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import cz.fit.tsm.model.UserRole;
import cz.fit.tsm.repository.CourseAssistantRepository;
import cz.fit.tsm.repository.CourseRepository;
import cz.fit.tsm.security.UserPrincipal;

@Service
public class AssistantScopeService {

 private final CourseRepository courseRepository;
 private final CourseAssistantRepository courseAssistantRepository;

 public AssistantScopeService(CourseRepository courseRepository,
 CourseAssistantRepository courseAssistantRepository) {
 this.courseRepository = courseRepository;
 this.courseAssistantRepository = courseAssistantRepository;
 }

 public List<UUID> readableCourseIds(UserPrincipal principal) {
 UserRole role = principal.getRole();
 if (role == null) {
 return List.of();
 }
 return switch (role) {
 case TEACHER -> courseRepository
 .findByTeacherIdAndArchivedAtIsNullOrderByNameAsc(principal.getId())
 .stream()
 .map(c -> c.getId())
 .collect(Collectors.toList());
 case TA -> courseAssistantRepository
 .findAllByAssistantId(principal.getId())
 .stream()
 .map(ca -> ca.getCourseId())
 .collect(Collectors.toList());
 default -> List.of();
 };
 }

 public boolean canRead(UserPrincipal principal, UUID courseId) {
 UserRole role = principal.getRole();
 if (role == null) {
 return false;
 }
 return switch (role) {
 case TEACHER -> courseRepository
 .findByIdAndTeacherId(courseId, principal.getId())
 .isPresent();
 case TA -> courseAssistantRepository
 .existsByCourseIdAndAssistantId(courseId, principal.getId());
 default -> false;
 };
 }
}
