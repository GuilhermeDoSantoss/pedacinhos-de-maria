#!/usr/bin/env python3
"""Gera as legendas de narração do vídeo de demonstração e a versão legendada do MP4.

    python3 scripts/docs/demo/legendar-video.py            # valida e grava o .srt
    python3 scripts/docs/demo/legendar-video.py --render   # também gera o MP4 legendado (requer ffmpeg com libass)

Entrada: docs/assets/readme/video/pedacinhos-de-maria-sem-legendas.mp4 (gravado por gravar-video.mjs).
Saídas:  docs/assets/readme/video/pedacinhos-de-maria-legendas.srt
         docs/assets/readme/video/pedacinhos-de-maria-com-legendas.mp4 (com --render)

As legendas ficam numa faixa opaca de 130 px na base do quadro (y >= 950), abaixo da moldura do celular e da
cozinha (que terminam em y = 946): nunca cobrem botões, formulários ou dados da tela. A faixa substitui a
legenda de cena do palco, porque a narração já descreve cada cena. Fonte: Inter Medium 44 px, branca sobre
fundo #1d1512 (contraste acima de 15:1), no máximo 2 linhas e 46 caracteres por linha, leitura até ~18 cps.
"""
import os, subprocess, sys, tempfile

RAIZ = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", ".."))
VIDEO = os.path.join(RAIZ, "docs", "assets", "readme", "video")
ENTRADA = os.path.join(VIDEO, "pedacinhos-de-maria-sem-legendas.mp4")
DURACAO = 183.8

# (início_s, fim_s, cena, "linha 1|linha 2") — tempos alinhados às trocas de cena do vídeo sem legendas.
CUES = [
    # 0.0–5.6 cartão de abertura
    (0.4, 5.5, "Abertura", "Desenvolvi o Pedacinhos de Maria, um sistema|de pedidos para um restaurante familiar."),
    # 5.6–13.0 landing
    (5.7, 9.3, "Landing Page", "Ele conecta atendimento, pedidos|e cozinha em tempo real."),
    (9.4, 12.9, "Landing Page", "A landing page é a porta de entrada|do restaurante."),
    # 13.0–18.8 cardápio
    (13.1, 18.7, "1. O cliente abre o cardápio", "No celular, o cliente abre o cardápio do dia,|sem login e sem cadastro."),
    # 18.8–37.8 montagem
    (18.9, 24.8, "2. Monta o pedido", "Ele escolhe o prato e o acompanhamento,|vendo o preço de cada opção."),
    (24.9, 29.8, "2. Monta o pedido", "Os extras são opcionais. Com o ovo frito,|o total estimado se atualiza."),
    (29.9, 33.4, "2. Monta o pedido", "Depois vêm as bebidas:|escolho um Guaraná lata."),
    (33.5, 37.7, "2. Monta o pedido", "Esse total é só uma estimativa: o valor|oficial é recalculado no servidor."),
    # 37.8–62.9 dados mínimos
    (37.9, 41.8, "3. Dados mínimos", "Peço apenas dados mínimos.|Primeiro, o nome para a retirada."),
    (41.9, 45.8, "3. Dados mínimos", "Depois, o horário em que|o cliente quer retirar o pedido."),
    (45.9, 50.6, "3. Dados mínimos", "Ele informa se vai consumir no local|ou levar para viagem."),
    (50.7, 54.2, "3. Dados mínimos", "O telefone serve apenas|para o contato sobre o pedido."),
    (54.3, 57.9, "3. Dados mínimos", "E o aviso por WhatsApp só existe|com consentimento explícito."),
    (58.0, 62.8, "3. Dados mínimos", "Por fim, ele diz se precisa|de talher descartável."),
    # 62.9–74.4 pagamento no balcão
    (62.9, 66.6, "4. Pagamento no balcão", "No pagamento, há duas opções:|PIX online ou balcão."),
    (66.7, 70.6, "4. Pagamento no balcão", "No balcão: dinheiro, PIX presencial,|cartão de crédito ou débito."),
    (70.7, 74.3, "4. Pagamento no balcão", "Neste pedido, escolho dinheiro|e confirmo o envio."),
    # 74.4–78.8 confirmado
    (74.4, 78.7, "5. Pedido confirmado", "No balcão, o pedido entra direto na cozinha|e é pago na retirada."),
    # 78.8–87.8 backend
    (78.8, 83.3, "Por dentro do backend", "No backend, Java 21 e Spring Boot validam|as regras e recalculam o total."),
    (83.4, 87.7, "Por dentro do backend", "O pedido é gravado no MongoDB e publicado|para a cozinha via WebSocket/STOMP."),
    # 87.8–93.9 preparo
    (87.8, 93.8, "6. A cozinha inicia o preparo", "A cozinha inicia o preparo,|e o cliente vê o novo status no celular."),
    # 93.9–99.6 pronto
    (93.9, 99.5, "7. Pedido pronto (READY)", "Quando a cozinha marca o pedido como pronto,|o status do cliente muda em tempo real."),
    # 99.6–106.2 WhatsApp
    (99.6, 106.1, "Aviso por WhatsApp", "Com consentimento, a cozinha avisa|pelo WhatsApp. Aqui, a Meta é simulada."),
    # 106.2–111.2 cartão ONLINE
    (106.2, 111.1, "Pagamento ONLINE", "No pedido online, o pagamento é só PIX|Copia e Cola, exibido no próprio app."),
    # 111.2–159.1 pedido online
    (111.3, 116.9, "8. Pedido ONLINE", "Agora, um pedido online.|O cliente monta o pedido pelo mesmo fluxo."),
    (117.0, 123.9, "8. Pedido ONLINE", "Cada etapa é curta e pensada para o celular,|para reduzir erros e desistências."),
    (124.0, 130.0, "8. Pedido ONLINE", "Os mesmos dados mínimos: nome,|horário de retirada e tipo de pedido."),
    (130.1, 136.9, "8. Pedido ONLINE", "Nenhuma conta é criada. Os dados existem|apenas para atender este pedido."),
    (137.0, 143.9, "8. Pedido ONLINE", "Telefone e consentimento do WhatsApp|seguem as mesmas regras do balcão."),
    (144.0, 147.9, "8. Pedido ONLINE", "Confirmo os últimos detalhes|do pedido."),
    (148.0, 151.9, "8. Pedido ONLINE", "Desta vez, escolho pagar agora com PIX|e envio o pedido."),
    (152.0, 155.4, "8. Pedido ONLINE", "O backend cria a cobrança e o app|mostra o PIX Copia e Cola."),
    (155.5, 159.0, "8. Pedido ONLINE", "Um toque copia o código,|e o prazo para pagar fica visível."),
    # 159.1–162.6
    (159.1, 162.6, "A cozinha ainda não recebeu", "Repare: a cozinha ainda|não recebeu este pedido."),
    # 162.6–168.8 painel de confirmação
    (162.7, 165.6, "Confirmação (simulada)", "Nesta demonstração,|a confirmação do PIX é simulada."),
    (165.7, 168.7, "Confirmação (simulada)", "No real: assinatura RSA,|fila SQS e HMAC."),
    # 168.8–176.0 confirmado
    (168.8, 172.3, "Pagamento confirmado", "Pagamento confirmado:|agora o pedido chega à cozinha."),
    (172.4, 175.9, "Pagamento confirmado", "E um evento repetido não confirma|o mesmo pagamento duas vezes."),
    # 176.0–183.8 encerramento
    (176.1, 179.9, "Encerramento", "Priorizei segurança, consistência|de pagamento e tempo real."),
    (180.0, 183.6, "Encerramento", "PIX real e WhatsApp real seguem|pendentes de homologação externa."),
]


def ts_srt(t):
    ms = int(round(t * 1000)); h, ms = divmod(ms, 3600000); m, ms = divmod(ms, 60000); s, ms = divmod(ms, 1000)
    return f"{h:02d}:{m:02d}:{s:02d},{ms:03d}"


def ts_ass(t):
    cs = int(round(t * 100)); h, cs = divmod(cs, 360000); m, cs = divmod(cs, 6000); s, cs = divmod(cs, 100)
    return f"{h}:{m:02d}:{s:02d}.{cs:02d}"


def validar():
    problemas, fim_anterior = [], 0.0
    for i, (a, b, _, txt) in enumerate(CUES, 1):
        linhas = txt.split("|")
        cps = len(txt.replace("|", " ")) / (b - a)
        if a < fim_anterior: problemas.append(f"#{i} sobrepõe a legenda anterior")
        if len(linhas) > 2: problemas.append(f"#{i} tem mais de 2 linhas")
        problemas += [f"#{i} linha com {len(l)} caracteres" for l in linhas if len(l) > 46]
        if cps > 18.5: problemas.append(f"#{i} rápida demais ({cps:.1f} caracteres/s)")
        if b - a < 1.5: problemas.append(f"#{i} dura menos de 1,5 s")
        fim_anterior = b
    if CUES[-1][1] > DURACAO: problemas.append("a última legenda passa do fim do vídeo")
    return problemas


ASS = """[Script Info]
ScriptType: v4.00+
PlayResX: 1920
PlayResY: 1080
WrapStyle: 2
ScaledBorderAndShadow: yes
YCbCr Matrix: TV.709

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Narracao,Inter Medium,44,&H00FFFFFF,&H00FFFFFF,&H00120C0A,&H00000000,0,0,0,0,100,100,0,0,1,1.2,0,5,80,80,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


def main():
    problemas = validar()
    if problemas:
        print("Legendas inválidas:", *problemas, sep="\n  ")
        sys.exit(1)
    srt = os.path.join(VIDEO, "pedacinhos-de-maria-legendas.srt")
    with open(srt, "w", encoding="utf-8", newline="\n") as f:
        for i, (a, b, _, txt) in enumerate(CUES, 1):
            f.write(f"{i}\n{ts_srt(a)} --> {ts_srt(b)}\n{txt.replace('|', chr(10))}\n\n")
    print(f"{len(CUES)} legendas válidas -> {os.path.relpath(srt, RAIZ)}")
    if "--render" not in sys.argv:
        return
    with tempfile.TemporaryDirectory() as tmp:
        ass = os.path.join(tmp, "legendas.ass")
        with open(ass, "w", encoding="utf-8") as f:
            f.write(ASS)
            for a, b, _, txt in CUES:
                f.write(f"Dialogue: 0,{ts_ass(a)},{ts_ass(b)},Narracao,,0,0,0,,{{\\pos(960,1017)}}{txt.replace('|', chr(92) + 'N')}\n")
        faixa = ("drawbox=x=0:y=950:w=iw:h=130:color=0x1d1512@1:t=fill,"
                 "drawbox=x=0:y=950:w=iw:h=2:color=0xB8463D@0.7:t=fill,"
                 f"ass={ass}")
        saida = os.path.join(VIDEO, "pedacinhos-de-maria-com-legendas.mp4")
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", ENTRADA, "-vf", faixa, "-c:v", "libx264",
                        "-preset", "slow", "-crf", "22", "-profile:v", "high", "-pix_fmt", "yuv420p", "-r", "30",
                        "-movflags", "+faststart", "-an", saida], check=True)
        print(f"vídeo legendado -> {os.path.relpath(saida, RAIZ)}")


if __name__ == "__main__":
    main()
