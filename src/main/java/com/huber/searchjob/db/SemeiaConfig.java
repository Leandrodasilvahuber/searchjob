package com.huber.searchjob.db;

import com.huber.searchjob.engine.CvContexto;
import com.huber.searchjob.engine.Localidade;
import com.huber.searchjob.engine.RespostasFixas;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Na subida, cria os portais e os provedores de IA que faltam (os provedores vêm da config antiga na primeira vez) e o
 * prompt padrão dos modelos que ainda não têm.
 */
@Component
@Order(0)
public class SemeiaConfig implements ApplicationRunner {
    private final PortalRepo portais;
    private final IaProvedorRepo provedores;
    private final KvRepo kv;
    private final IaPromptRepo prompts;

    public SemeiaConfig(PortalRepo portais, IaProvedorRepo provedores, KvRepo kv, IaPromptRepo prompts) {
        this.portais = portais;
        this.provedores = provedores;
        this.kv = kv;
        this.prompts = prompts;
    }

    @Override
    public void run(ApplicationArguments args) {
        portais.semear();
        kv.remover(KvRepo.CONFIG, "portais"); // a lista de portais agora é fixa (Portais e IA)
        provedores.semear(kv);
        // uma vez só: o laguna free leva até 2,5 min num texto longo e o prazo de 120s cortava a resposta
        if (!kv.booleano(KvRepo.CONFIG, "migrou_prazo_ia_180", false)) {
            provedores.prazoMinimo(180);
            kv.put(KvRepo.CONFIG, "migrou_prazo_ia_180", "true");
        }
        // fatos do candidato que antes estavam escritos no código: agora editáveis em Dados fixos e Preferências
        padrao(KvRepo.DADO, RespostasFixas.ANOS, RespostasFixas.ANOS_PADRAO);
        padrao(KvRepo.DADO, CvContexto.AREAS, CvContexto.AREAS_PADRAO);
        padrao(KvRepo.DADO, "disponibilidade_inicio", "Imediata.");
        padrao(KvRepo.PREF, Localidade.PRESENCIAL, Localidade.PRESENCIAL_PADRAO);
        padrao(KvRepo.PREF, Localidade.HIBRIDO, Localidade.HIBRIDO_PADRAO);
        padrao(KvRepo.PREF, "somente_remoto", "nao");
        // uma vez só (dez/2026): a busca passou a aceitar Nordeste e MG em presencial, híbrido e remoto
        if (!kv.booleano(KvRepo.CONFIG, "migrou_nordeste_mg", false)) {
            kv.put(KvRepo.PREF, Localidade.PRESENCIAL, Localidade.NORDESTE_MG);
            kv.put(KvRepo.PREF, Localidade.HIBRIDO, Localidade.NORDESTE_MG);
            kv.put(KvRepo.PREF, "somente_remoto", "nao");
            kv.put(KvRepo.CONFIG, "migrou_nordeste_mg", "true");
        }
        padrao(KvRepo.PREF, "salario_minimo", "2000");
        padrao(KvRepo.PREF, "junior_stacks", com.huber.searchjob.engine.FiltroVaga.JUNIOR_STACKS_PADRAO);
        kv.remover(KvRepo.CONFIG, "relatorio_desktop");
        prompts.semear(provedores.todos().stream().flatMap(p -> p.modelos().stream()).distinct().toList());
    }

    private void padrao(String tabela, String chave, String valor) {
        if (kv.get(tabela, chave, null) == null) kv.put(tabela, chave, valor);
    }
}
