# PROV-04 — Sudo Error Classification and Diagnostics

## Overview

Improved sudo authentication error detection and diagnostic messages
in the Python client.

## Problem

The previous implementation searched both standard output (stdout)
and standard error (stderr) for authentication-related phrases.

This could incorrectly classify unrelated command errors as sudo
authentication failures and fail to recognize missing passwords.

## Changes Implemented

- Improved sudo authentication error classification.
- Added missing password detection.
- Improved handling of multiple error messages.
- Restricted authentication detection to stderr.
- Added clearer authentication error messages.
- Preserved existing operation execution and feedback behaviour.

## Implementation

- `is_sudo_auth_failure()` identifies recognized authentication errors.
- `sudo_auth_messages()` provides an appropriate diagnostic message.
- `run_sudo()` and `run_sudo_with_content()` use the improved
  error handling.

## Expected Behaviour

| Scenario | Expected behaviour |
|---|---|
| Incorrect password | Display incorrect password message |
| Missing password | Display missing password message |
| Other authentication failure | Display authentication error |
| Unrelated command failure | Follow existing command failure handling |
| Successful command | Continue normal execution |

Sudo authentication failures remain local to the client.
The affected operation remains approved, allowing the administrator
to retry after reviewing any partial changes.

## Files Modified

- `client/operations/shell.py`
- `client/tests/test_shell.py`

## Testing

Seven additional regression tests were implemented alongside
the three existing tests.

All 10 tests passed.

To run the tests from the client directory:

    python -m pytest tests/test_shell.py -v

## Limitations

Authentication detection supports recognized English sudo error
messages. Testing was performed using simulated command responses.
Live Linux sudo execution has not been verified.