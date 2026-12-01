package hr.algebra.sitelog.ai.domain;

import java.util.Arrays;
import java.util.List;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * {@code incident_draft.affected_crews} (text) as a list of crew names, one per line.
 *
 * <p>The column holds the <b>names</b> of the affected crews as they were when the draft was
 * made (the V4 demo rows use the same form), not ids: a draft is a proposal to be reviewed, and
 * the supervisor's form resolves the names back to the active crews ({@code crew.name} is
 * unique). A line break separates the names because a crew name is a single-line field.
 */
@Converter
public class CrewNamesConverter implements AttributeConverter<List<String>, String> {

	static final String SEPARATOR = "\n";

	@Override
	public String convertToDatabaseColumn(List<String> names) {
		if (names == null || names.isEmpty()) {
			return null;
		}
		return String.join(SEPARATOR, names);
	}

	@Override
	public List<String> convertToEntityAttribute(String column) {
		if (column == null || column.isBlank()) {
			return List.of();
		}
		return Arrays.stream(column.split(SEPARATOR)).map(String::strip).filter(name -> !name.isEmpty()).toList();
	}

}
