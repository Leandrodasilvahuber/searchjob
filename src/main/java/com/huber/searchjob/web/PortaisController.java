package com.huber.searchjob.web;

import com.huber.searchjob.db.IaProvedorRepo;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Provedores de IA do fallback (URL, chave, modelos e ordem). */
@Controller
public class PortaisController {
    private final IaProvedorRepo provedores;

    public PortaisController(IaProvedorRepo provedores) {
        this.provedores = provedores;
    }

    @GetMapping("/portais")
    public String tela(Model m) {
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

    @PostMapping("/ia/{id}/excluir")
    public String excluirIa(@PathVariable long id) {
        provedores.excluir(id);
        return "redirect:/portais#ia";
    }

    private static String erro(IllegalArgumentException e) {
        return "redirect:/portais?erro=" + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8);
    }
}
