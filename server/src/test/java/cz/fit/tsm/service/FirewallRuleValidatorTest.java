package cz.fit.tsm.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FirewallRuleValidatorTest {

	private final FirewallRuleValidator validator = new FirewallRuleValidator();

	@Test
	void iptables_emptyIsValid() {
		assertThat(validator.validateIptables("").valid()).isTrue();
		assertThat(validator.validateIptables(null).valid()).isTrue();
	}

	@Test
	void iptables_savefileFormLineValid() {
		String text = "*filter\n:INPUT DROP [0:0]\n-A INPUT -p tcp --dport 22 -j ACCEPT\nCOMMIT";
		assertThat(validator.validateIptables(text).valid()).isTrue();
	}

	@Test
	void iptables_commandFormLineValid() {
		assertThat(validator.validateIptables("iptables -A INPUT -j DROP").valid()).isTrue();
	}

	@Test
	void iptables_commentAndBlankSkipped() {
		assertThat(validator.validateIptables("# comment\n\n-A INPUT -j DROP").valid()).isTrue();
	}

	@Test
	void iptables_garbageLineRejectedWithLineNumber() {
		FirewallRuleValidator.ValidationResult r = validator.validateIptables("-A INPUT -j DROP\nnot a rule");
		assertThat(r.valid()).isFalse();
		assertThat(r.errorKey()).isEqualTo("teacher.firewall.invalid.iptablesLine");
		assertThat(r.lineNumber()).isEqualTo(2);
	}

	@Test
	void iptables_injectionRejected() {
		for (String bad : new String[] {
				"-A INPUT `whoami`",
				"-A INPUT $(x)",
				"-A INPUT; rm -rf /",
				"-A INPUT | sh",
				"-A INPUT & x",
				"-A INPUT < /etc",
				"-A INPUT > /etc",
				"-A INPUT\r",
				"-A INPUT \u0000 x" }) {
			FirewallRuleValidator.ValidationResult r = validator.validateIptables(bad);
			assertThat(r.valid()).as("input: %s", bad).isFalse();
			assertThat(r.errorKey()).as("input: %s", bad).isEqualTo("teacher.firewall.invalid.injection");
		}
	}

	@Test
	void iptables_lineTooLong() {
		String longLine = "-A INPUT " + "x".repeat(513);
		FirewallRuleValidator.ValidationResult r = validator.validateIptables(longLine);
		assertThat(r.valid()).isFalse();
		assertThat(r.errorKey()).isEqualTo("teacher.firewall.invalid.lineTooLong");
	}

	@Test
	void iptables_tooLarge() {
		String huge = "-A INPUT -j DROP\n".repeat(5000); // > 64 KB
		FirewallRuleValidator.ValidationResult r = validator.validateIptables(huge);
		assertThat(r.valid()).isFalse();
		assertThat(r.errorKey()).isEqualTo("teacher.firewall.invalid.tooLarge");
	}

	@Test
	void hostsAllow_valid() {
		assertThat(validator.validateHostsAllow("# c\nsshd : 10.0.0.0/8\nALL : LOCAL").valid()).isTrue();
	}

	@Test
	void hostsAllow_missingColonRejected() {
		FirewallRuleValidator.ValidationResult r = validator.validateHostsAllow("sshd 10.0.0.1");
		assertThat(r.valid()).isFalse();
		assertThat(r.errorKey()).isEqualTo("teacher.firewall.invalid.hostsAllowLine");
		assertThat(r.lineNumber()).isEqualTo(1);
	}

	@Test
	void hostsAllow_injectionRejected() {
		FirewallRuleValidator.ValidationResult r = validator.validateHostsAllow("sshd : `x`");
		assertThat(r.valid()).isFalse();
		assertThat(r.errorKey()).isEqualTo("teacher.firewall.invalid.injection");
	}
}
