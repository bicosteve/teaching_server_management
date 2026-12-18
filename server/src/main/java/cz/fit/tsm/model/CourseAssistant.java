package cz.fit.tsm.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "course_assistants", uniqueConstraints = @UniqueConstraint(columnNames = { "course_id", "assistant_id" }))
public class CourseAssistant {

 @Id
 @GeneratedValue(strategy = GenerationType.UUID)
 private UUID id;

 @Column(name = "course_id", nullable = false)
 private UUID courseId;

 @Column(name = "assistant_id", nullable = false)
 private UUID assistantId;

 protected CourseAssistant() {
 }

 public CourseAssistant(UUID courseId, UUID assistantId) {
  this.courseId = courseId;
  this.assistantId = assistantId;
 }

 public UUID getId() {
  return id;
 }

 public UUID getCourseId() {
  return courseId;
 }

 public UUID getAssistantId() {
  return assistantId;
 }
}
