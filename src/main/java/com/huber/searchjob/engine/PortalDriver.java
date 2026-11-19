package com.huber.searchjob.engine;

import com.huber.searchjob.db.Cv;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public interface PortalDriver {
    String nome();

    List<Vaga> buscar(String termo, int max) throws Exception;

    /** Candidata-se à vaga. Em dry-run, preenche tudo mas não envia. */
    Desfecho candidatar(Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar) throws Exception;

    /**
     * Abre no navegador uma página que só existe com a sessão ativa e diz se está logado. Null se o portal não sabe
     * conferir (ex.: busca e candidatura sem conta) ou se o navegador falhou.
     */
    default Boolean logado() {
        return null;
    }

    /** Abre a tela de login do portal no navegador. False se o portal não tem tela de login. */
    default boolean abrirLogin() {
        return false;
    }

    /**
     * True se o login automático do portal é só pelo botão "Entrar com LinkedIn", nunca pelo e-mail/senha do portal.
     * Regra do Huber: todos os portais entram sempre pelo LinkedIn.
     */
    default boolean loginSoPeloLinkedin() {
        return true;
    }

    /**
     * True se o portal deixa escolher o CV na inscrição (LinkedIn, Indeed): o robô confere e troca pelo CV deste sistema
     * antes de enviar ({@link TrocaCv}).
     */
    default boolean trocaCvNaInscricao() {
        return false;
    }

    /** True se a aba aberta é uma tela de login (do portal, LinkedIn ou Google). Portal sem navegador: true (nada a abrir). */
    default boolean telaDeLoginAberta() {
        return true;
    }

    /** True se a página aberta no navegador mostra CAPTCHA (só você resolve). */
    default boolean pedeCaptcha() {
        return false;
    }

    /** Descrição curta da página aberta (URL e avisos), para diagnosticar um login que não entrou. */
    default String diagnostico() {
        return "";
    }

    /** Completa a vaga antes dos filtros (ex.: descrição que a busca não traz); devolve a própria vaga se não há o que buscar. */
    default Vaga detalhar(Vaga v) {
        return v;
    }

    /** Recebe o log da sessão, para o driver contar o que está fazendo (ex.: os passos no site da empresa). */
    default void observar(Consumer<String> log) {}

    /** Libera recursos (navegador). */
    default void fechar() {}

    enum Status { ENVIADA, PRONTA_DRY_RUN, PULADA, ERRO, PRECISA_USUARIO }

    record Desfecho(Status status, String motivo) {}
}
