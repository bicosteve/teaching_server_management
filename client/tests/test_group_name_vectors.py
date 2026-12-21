"""Cross-language fixtures catch normalization, year and truncation drift."""
import json
from pathlib import Path

import pytest

from operations.handlers.groups import course_group_name, team_group_name

VECTORS = json.loads((Path(__file__).resolve().parents[2] /
    'server/src/test/resources/linux-group-names.json').read_text())


@pytest.mark.parametrize('vector', VECTORS)
def test_group_name_vector(vector):
    def derive():
        if vector['kind'] == 'course':
            return course_group_name(vector['course'], vector['year'])
        return team_group_name(vector['course'], vector['year'], vector['team'])
    if vector['want'] is None:
        with pytest.raises(ValueError):
            derive()
    else:
        assert derive() == vector['want']
