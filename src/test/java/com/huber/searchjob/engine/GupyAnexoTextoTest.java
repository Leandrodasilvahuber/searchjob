package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** O nome de arquivo anexado se reconhece no texto cru; "Formatos aceitos: PDF" não é anexo. */
class GupyAnexoTextoTest {
    @Test
    void reconheceArquivoJaAnexado() throws Exception {
        Field f = GupyDriver.class.getDeclaredField("ARQUIVO_ANEXADO");
        f.setAccessible(true);
        Pattern p = (Pattern) f.get(null);
        assertTrue(p.matcher("anexe seu currículo *\ncv-leandro_2026.pdf\nremover").find());
        assertTrue(p.matcher("curriculo.docx").find());
        assertFalse(p.matcher("anexe seu currículo *\nformatos aceitos: .pdf, .doc\nadicionar arquivo").find());
        assertFalse(p.matcher("tamanho máximo 5mb (pdf)").find());
    }
}
