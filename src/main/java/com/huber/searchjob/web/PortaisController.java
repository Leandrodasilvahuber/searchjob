package com.huber.searchjob.web;

import com.huber.searchjob.db.IaProvedorRepo;
import com.huber.searchjob.engine.Credenciais;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Logins dos portais (no .env) e provedores de IA do fallback (URL, chave, modelos e ordem). */
@Controller
public class PortaisController {
    private final IaProvedorRepo provedores;
    private final Credenciais credenciais;

    public PortaisController(IaProvedorRepo provedores, Credenciais credenciais) {
        this.provedores = provedores;
        this.credenciais = credenciais;
    }

    @GetMapping("/portais")
    public String tela(Model m) {
        m.addAttribute("logins", credenciais.resumos());
        m.addAttribute("provedores", provedores.resumos());
        m.addAttribute("pagina", "portais");
        return "portais";
    }

    @GetMapping("/credenciais")
    public String antiga() {
        return "redirect:/portais";
    }

    /** Cria (id 0) ou atualiza um provedor de IA. Chave em branco mantém a atual. */
    @PostMapping("/ia")
    public String salvarIa(@RequestParam(defaultValue = "0") long id, @RequestParam String nome, @RequestParam String url,
                           @RequestParam(defaultValue = "") String chave, @RequestParam(defaultValue = "") String modelos,
                           @RequestParam(defaultValue = "0") int ordem, @RequestParam(defaultValue = "false") boolean ativo,
                           @RequestParam(defaultValue = "3000") int intervaloMs, @RequestParam(defaultValue = "120") int timeoutS,
                           @RequestParam(defaultValue = "1") int tentativas) {
        try {
            provedores.salvar(id, nome, url, chave, modelos, ordem, ativo, intervaloMs, timeoutS, tentativas);
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
        return "redirect:/portais#ia";
    }

    /** Login de um portal no .env. Senha em branco mantém a atual; a senha nunca volta para a tela. */
    @PostMapping("/logins")
    public String salvarLogin(@RequestParam String site, @RequestParam(defaultValue = "") String email,
                              @RequestParam(defaultValue = "") String senha) {
        try {
            credenciais.configurar(site, email, senha);
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
        return "redirect:/portais#logins";
    }

    @PostMapping("/logins/{site}/remover")
    public String removerLogin(@PathVariable String site) {
        try {
            credenciais.remover(site);
        } catch (IllegalArgumentException e) {
            return erro(e);
        }
        return "redirect:/portais#logins";
    }

    @PostMapping("/ia/{id}/excluir")
    public String excluirIa(@PathVariable long id) {
        provedores.excluir(id);
        return "redirect:/portais#ia";
    }

    private static String erro(IllegalArgumentException e) {
        return "redirect:/portais?erro=" + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8);
    }
}
