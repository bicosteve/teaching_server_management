package cz.fit.tsm.dto;

import java.util.List;

public record DeleteStudentsRequest(List<String> logins) {
}
