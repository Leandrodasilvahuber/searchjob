package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

class TelaDeLoginCaptchaTest {
    @Test
    void reconheceIFrameDeCaptcha() {
        WebDriver d = mock(WebDriver.class);
        WebElement iframe = mock(WebElement.class);
        when(d.findElements(org.mockito.ArgumentMatchers.any(By.class))).thenReturn(List.of(iframe));

        assertTrue(TelaDeLogin.pedeCaptcha(d));
    }

    @Test
    void reconheceTextoDoCloudflare() {
        WebDriver d = mock(WebDriver.class);
        WebElement body = mock(WebElement.class);
        when(d.findElements(org.mockito.ArgumentMatchers.any(By.class))).thenReturn(List.of());
        when(d.getTitle()).thenReturn("Just a moment");
        when(d.findElement(By.tagName("body"))).thenReturn(body);
        when(body.getText()).thenReturn("Checking your browser before accessing the site");

        assertTrue(TelaDeLogin.pedeCaptcha(d));
    }

    @Test
    void naoConfundePaginaNormal() {
        WebDriver d = mock(WebDriver.class);
        WebElement body = mock(WebElement.class);
        when(d.findElements(org.mockito.ArgumentMatchers.any(By.class))).thenReturn(List.of());
        when(d.getTitle()).thenReturn("Painel de vagas");
        when(d.findElement(By.tagName("body"))).thenReturn(body);
        when(body.getText()).thenReturn("Entre com seu usuário e senha");

        assertFalse(TelaDeLogin.pedeCaptcha(d));
    }
}
