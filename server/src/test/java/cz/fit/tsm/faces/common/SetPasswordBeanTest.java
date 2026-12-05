package cz.fit.tsm.faces.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import cz.fit.tsm.service.PasswordResetTokenService;
import cz.fit.tsm.service.PasswordResetTokenService.ConsumeResult;

class SetPasswordBeanTest {

    private PasswordResetTokenService tokenService;
    private SetPasswordBean bean;

    @BeforeEach
    void setUp() {
        tokenService = Mockito.mock(PasswordResetTokenService.class);
        bean = new SetPasswordBean(tokenService);
        bean.setToken("tok");
    }

    @Test
    void submit_blankPassword_doesNotConsume() {
        bean.setPassword("");
        bean.setConfirmPassword("");

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.invalidInput", bean.getMessageKey());
        verify(tokenService, never()).consume(anyString(), anyString());
    }

    @Test
    void submit_shortPassword_doesNotConsume() {
        bean.setPassword("short");
        bean.setConfirmPassword("short");

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.invalidInput", bean.getMessageKey());
        verify(tokenService, never()).consume(anyString(), anyString());
    }

    @Test
    void submit_mismatch_doesNotConsume() {
        bean.setPassword("GoodPassword1");
        bean.setConfirmPassword("Different1234");

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.invalidInput", bean.getMessageKey());
        verify(tokenService, never()).consume(anyString(), anyString());
    }

    @Test
    void submit_expiredToken_showsGenericError() {
        bean.setPassword("GoodPassword1");
        bean.setConfirmPassword("GoodPassword1");
        when(tokenService.consume("tok", "GoodPassword1")).thenReturn(ConsumeResult.EXPIRED);

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.tokenRejected", bean.getMessageKey());
    }

    @Test
    void submit_usedToken_showsGenericError() {
        bean.setPassword("GoodPassword1");
        bean.setConfirmPassword("GoodPassword1");
        when(tokenService.consume("tok", "GoodPassword1")).thenReturn(ConsumeResult.USED);

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.tokenRejected", bean.getMessageKey());
    }

    @Test
    void submit_invalidToken_showsGenericError() {
        bean.setPassword("GoodPassword1");
        bean.setConfirmPassword("GoodPassword1");
        when(tokenService.consume("tok", "GoodPassword1")).thenReturn(ConsumeResult.INVALID);

        bean.submit();

        assertFalse(bean.isSuccess());
        assertEquals("setPassword.tokenRejected", bean.getMessageKey());
    }

    @Test
    void submit_valid_showsSuccess() {
        bean.setPassword("GoodPassword1");
        bean.setConfirmPassword("GoodPassword1");
        when(tokenService.consume("tok", "GoodPassword1")).thenReturn(ConsumeResult.OK);

        bean.submit();

        assertTrue(bean.isSuccess());
        assertEquals("setPassword.success", bean.getMessageKey());
        verify(tokenService).consume("tok", "GoodPassword1");
    }
}
