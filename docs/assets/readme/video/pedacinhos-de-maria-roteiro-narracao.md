# Roteiro de narração — vídeo de demonstração do Pedacinhos de Maria

Este roteiro acompanha as duas versões do vídeo de demonstração (3 min 04 s, 1920×1080, 30 fps):

| Arquivo | Para que serve |
|---|---|
| [`pedacinhos-de-maria-com-legendas.mp4`](pedacinhos-de-maria-com-legendas.mp4?raw=true) | Apresentação pronta: a narração aparece como legenda sincronizada na base da tela. |
| [`pedacinhos-de-maria-sem-legendas.mp4`](pedacinhos-de-maria-sem-legendas.mp4?raw=true) | Base para gravar a própria voz. Mantém as legendas curtas de cena do palco. |
| [`pedacinhos-de-maria-legendas.srt`](pedacinhos-de-maria-legendas.srt) | As mesmas 40 legendas em SRT, para YouTube, LinkedIn ou um editor de vídeo. |

As duas versões têm as mesmas cenas, na mesma ordem, com a mesma duração (183,8 s, 5.515 quadros). A diferença é só a faixa da base do quadro: na versão com legendas, ela mostra a narração; na versão sem legendas, mostra o título e a descrição curta de cada cena.

> **O que o vídeo mostra, e o que não mostra.** A gravação foi feita no ambiente local de testes, com o backend real (Java 21 + Spring Boot), MongoDB real e WebSocket/STOMP real. A OpenPix e a API do WhatsApp (Meta) são **simuladas**: nenhum pagamento real nem mensagem real acontece. Todos os nomes e telefones são fictícios. A homologação com os serviços reais é uma etapa separada, descrita em [`docs/operations/FINALIZACAO-PROJETO.md`](../../../operations/FINALIZACAO-PROJETO.md).

## Como usar este roteiro

- **Ritmo.** O texto completo tem 443 palavras em 3 minutos, cerca de 145 palavras por minuto: um ritmo de conversa, sem pressa.
- **Sincronia.** Cada fala tem o tempo em que entra e sai. Se você narrar por cima do vídeo sem legendas, comece cada frase no tempo de "Entra". Terminar um pouco antes do "Sai" é melhor do que atropelar a cena seguinte.
- **Respiração.** As trocas de cena são os melhores pontos para respirar: 0:13, 0:38, 1:03, 1:14, 1:19, 1:28, 1:46, 1:51, 2:39 e 2:56.
- **Tom.** Fale como quem mostra um trabalho de que se orgulha, para alguém que entende de tecnologia: em primeira pessoa e sem jargão desnecessário. Os termos técnicos (Spring Boot, MongoDB, WebSocket, RSA, HMAC) aparecem quando a tela os mostra.
- **Regenerar.** As legendas vêm de [`scripts/docs/demo/legendar-video.py`](../../../../scripts/docs/demo/legendar-video.py). Para mudar uma fala, edite a lista `CUES` nesse script e rode `python3 scripts/docs/demo/legendar-video.py --render`. O script recusa legendas com mais de 2 linhas, mais de 46 caracteres por linha, leitura acima de cerca de 18 caracteres por segundo ou sobreposição.

## Roteiro sincronizado, cena a cena

### 1. Abertura · 0:00.4–0:05.5

**Na tela:** Cartão de abertura com o nome do sistema e o aviso de ambiente local com dados fictícios.

| Entra | Sai | Fala |
|---|---|---|
| 0:00.4 | 0:05.5 | Desenvolvi o Pedacinhos de Maria, um sistema de pedidos para um restaurante familiar. |

### 2. Landing Page · 0:05.7–0:12.9

**Na tela:** Landing Page: rolagem até os acessos de cliente, cozinha e administração.

| Entra | Sai | Fala |
|---|---|---|
| 0:05.7 | 0:09.3 | Ele conecta atendimento, pedidos e cozinha em tempo real. |
| 0:09.4 | 0:12.9 | A landing page é a porta de entrada do restaurante. |

### 3. 1. O cliente abre o cardápio · 0:13.1–0:18.7

**Na tela:** Customer App no celular, à esquerda; Kitchen Dashboard vazia, à direita.

| Entra | Sai | Fala |
|---|---|---|
| 0:13.1 | 0:18.7 | No celular, o cliente abre o cardápio do dia, sem login e sem cadastro. |

### 4. 2. Monta o pedido · 0:18.9–0:37.7

**Na tela:** Prato, acompanhamento (batata frita), extra (ovo frito) e bebida (Guaraná lata); destaque no total estimado.

| Entra | Sai | Fala |
|---|---|---|
| 0:18.9 | 0:24.8 | Ele escolhe o prato e o acompanhamento, vendo o preço de cada opção. |
| 0:24.9 | 0:29.8 | Os extras são opcionais. Com o ovo frito, o total estimado se atualiza. |
| 0:29.9 | 0:33.4 | Depois vêm as bebidas: escolho um Guaraná lata. |
| 0:33.5 | 0:37.7 | Esse total é só uma estimativa: o valor oficial é recalculado no servidor. |

### 5. 3. Dados mínimos · 0:37.9–1:02.8

**Na tela:** Nome, horário de retirada, tipo de pedido, telefone, consentimento de WhatsApp e talher descartável.

| Entra | Sai | Fala |
|---|---|---|
| 0:37.9 | 0:41.8 | Peço apenas dados mínimos. Primeiro, o nome para a retirada. |
| 0:41.9 | 0:45.8 | Depois, o horário em que o cliente quer retirar o pedido. |
| 0:45.9 | 0:50.6 | Ele informa se vai consumir no local ou levar para viagem. |
| 0:50.7 | 0:54.2 | O telefone serve apenas para o contato sobre o pedido. |
| 0:54.3 | 0:57.9 | E o aviso por WhatsApp só existe com consentimento explícito. |
| 0:58.0 | 1:02.8 | Por fim, ele diz se precisa de talher descartável. |

### 6. 4. Pagamento no balcão · 1:02.9–1:14.3

**Na tela:** Escolha entre PIX online e balcão; destaque nas 4 modalidades; seleção de Dinheiro e envio.

| Entra | Sai | Fala |
|---|---|---|
| 1:02.9 | 1:06.6 | No pagamento, há duas opções: PIX online ou balcão. |
| 1:06.7 | 1:10.6 | No balcão: dinheiro, PIX presencial, cartão de crédito ou débito. |
| 1:10.7 | 1:14.3 | Neste pedido, escolho dinheiro e confirmo o envio. |

### 7. 5. Pedido confirmado · 1:14.4–1:18.7

**Na tela:** Tela de confirmação no celular; o ticket aparece em AGUARDANDO na cozinha, com destaque.

| Entra | Sai | Fala |
|---|---|---|
| 1:14.4 | 1:18.7 | No balcão, o pedido entra direto na cozinha e é pago na retirada. |

### 8. Por dentro do backend · 1:18.8–1:27.7

**Na tela:** Painel com as etapas do Spring Boot e o documento real gravado no MongoDB.

| Entra | Sai | Fala |
|---|---|---|
| 1:18.8 | 1:23.3 | No backend, Java 21 e Spring Boot validam as regras e recalculam o total. |
| 1:23.4 | 1:27.7 | O pedido é gravado no MongoDB e publicado para a cozinha via WebSocket/STOMP. |

### 9. 6. A cozinha inicia o preparo · 1:27.8–1:33.8

**Na tela:** Ticket vai para PREPARANDO; o celular mostra “Em preparo”.

| Entra | Sai | Fala |
|---|---|---|
| 1:27.8 | 1:33.8 | A cozinha inicia o preparo, e o cliente vê o novo status no celular. |

### 10. 7. Pedido pronto (READY) · 1:33.9–1:39.5

**Na tela:** Ticket vai para PRONTO; o celular mostra “Pronto para retirada”.

| Entra | Sai | Fala |
|---|---|---|
| 1:33.9 | 1:39.5 | Quando a cozinha marca o pedido como pronto, o status do cliente muda em tempo real. |

### 11. Aviso por WhatsApp · 1:39.6–1:46.1

**Na tela:** Botão “Avisar no WhatsApp” no ticket (simulador da API da Meta).

| Entra | Sai | Fala |
|---|---|---|
| 1:39.6 | 1:46.1 | Com consentimento, a cozinha avisa pelo WhatsApp. Aqui, a Meta é simulada. |

### 12. Pagamento ONLINE · 1:46.2–1:51.1

**Na tela:** Cartão: somente PIX Copia e Cola, sem cartão e sem redirecionamento.

| Entra | Sai | Fala |
|---|---|---|
| 1:46.2 | 1:51.1 | No pedido online, o pagamento é só PIX Copia e Cola, exibido no próprio app. |

### 13. 8. Pedido ONLINE · 1:51.3–2:39.0

**Na tela:** Novo pedido montado em ritmo rápido; escolha “Pagar agora com PIX”; tela com o código Copia e Cola e o prazo.

| Entra | Sai | Fala |
|---|---|---|
| 1:51.3 | 1:56.9 | Agora, um pedido online. O cliente monta o pedido pelo mesmo fluxo. |
| 1:57.0 | 2:03.9 | Cada etapa é curta e pensada para o celular, para reduzir erros e desistências. |
| 2:04.0 | 2:10.0 | Os mesmos dados mínimos: nome, horário de retirada e tipo de pedido. |
| 2:10.1 | 2:16.9 | Nenhuma conta é criada. Os dados existem apenas para atender este pedido. |
| 2:17.0 | 2:23.9 | Telefone e consentimento do WhatsApp seguem as mesmas regras do balcão. |
| 2:24.0 | 2:27.9 | Confirmo os últimos detalhes do pedido. |
| 2:28.0 | 2:31.9 | Desta vez, escolho pagar agora com PIX e envio o pedido. |
| 2:32.0 | 2:35.4 | O backend cria a cobrança e o app mostra o PIX Copia e Cola. |
| 2:35.5 | 2:39.0 | Um toque copia o código, e o prazo para pagar fica visível. |

### 14. A cozinha ainda não recebeu · 2:39.1–2:42.6

**Na tela:** Destaque na cozinha: o pedido online ainda não aparece.

| Entra | Sai | Fala |
|---|---|---|
| 2:39.1 | 2:42.6 | Repare: a cozinha ainda não recebeu este pedido. |

### 15. Confirmação (simulada) · 2:42.7–2:48.7

**Na tela:** Painel “Do PIX pago até a cozinha”: OpenPix → Lambda RSA → SQS/DLQ → Lambda HMAC → backend.

| Entra | Sai | Fala |
|---|---|---|
| 2:42.7 | 2:45.6 | Nesta demonstração, a confirmação do PIX é simulada. |
| 2:45.7 | 2:48.7 | No real: assinatura RSA, fila SQS e HMAC. |

### 16. Pagamento confirmado · 2:48.8–2:55.9

**Na tela:** Ticket em AGUARDANDO com o selo “Pago online · PIX”; o celular sai da tela do PIX.

| Entra | Sai | Fala |
|---|---|---|
| 2:48.8 | 2:52.3 | Pagamento confirmado: agora o pedido chega à cozinha. |
| 2:52.4 | 2:55.9 | E um evento repetido não confirma o mesmo pagamento duas vezes. |

### 17. Encerramento · 2:56.1–3:03.6

**Na tela:** Cartão final com a stack e o aviso de homologação externa pendente.

| Entra | Sai | Fala |
|---|---|---|
| 2:56.1 | 2:59.9 | Priorizei segurança, consistência de pagamento e tempo real. |
| 3:00.0 | 3:03.6 | PIX real e WhatsApp real seguem pendentes de homologação externa. |

## Texto contínuo para leitura

O mesmo conteúdo, sem tabela, para ensaiar em voz alta:

> Desenvolvi o Pedacinhos de Maria, um sistema de pedidos para um restaurante familiar. Ele conecta atendimento, pedidos e cozinha em tempo real. A landing page é a porta de entrada do restaurante.
>
> No celular, o cliente abre o cardápio do dia, sem login e sem cadastro. Ele escolhe o prato e o acompanhamento, vendo o preço de cada opção. Os extras são opcionais. Com o ovo frito, o total estimado se atualiza. Depois vêm as bebidas: escolho um Guaraná lata. Esse total é só uma estimativa: o valor oficial é recalculado no servidor.
>
> Peço apenas dados mínimos. Primeiro, o nome para a retirada. Depois, o horário em que o cliente quer retirar o pedido. Ele informa se vai consumir no local ou levar para viagem. O telefone serve apenas para o contato sobre o pedido. E o aviso por WhatsApp só existe com consentimento explícito. Por fim, ele diz se precisa de talher descartável.
>
> No pagamento, há duas opções: PIX online ou balcão. No balcão: dinheiro, PIX presencial, cartão de crédito ou débito. Neste pedido, escolho dinheiro e confirmo o envio. No balcão, o pedido entra direto na cozinha e é pago na retirada.
>
> No backend, Java 21 e Spring Boot validam as regras e recalculam o total. O pedido é gravado no MongoDB e publicado para a cozinha via WebSocket/STOMP. A cozinha inicia o preparo, e o cliente vê o novo status no celular. Quando a cozinha marca o pedido como pronto, o status do cliente muda em tempo real. Com consentimento, a cozinha avisa pelo WhatsApp. Aqui, a Meta é simulada.
>
> No pedido online, o pagamento é só PIX Copia e Cola, exibido no próprio app. Agora, um pedido online. O cliente monta o pedido pelo mesmo fluxo. Cada etapa é curta e pensada para o celular, para reduzir erros e desistências. Os mesmos dados mínimos: nome, horário de retirada e tipo de pedido. Nenhuma conta é criada. Os dados existem apenas para atender este pedido. Telefone e consentimento do WhatsApp seguem as mesmas regras do balcão. Confirmo os últimos detalhes do pedido. Desta vez, escolho pagar agora com PIX e envio o pedido. O backend cria a cobrança e o app mostra o PIX Copia e Cola. Um toque copia o código, e o prazo para pagar fica visível.
>
> Repare: a cozinha ainda não recebeu este pedido. Nesta demonstração, a confirmação do PIX é simulada. No real: assinatura RSA, fila SQS e HMAC. Pagamento confirmado: agora o pedido chega à cozinha. E um evento repetido não confirma o mesmo pagamento duas vezes.
>
> Priorizei segurança, consistência de pagamento e tempo real. PIX real e WhatsApp real seguem pendentes de homologação externa.

## Versão estendida para apresentação ao vivo

Use este texto quando apresentar o projeto sem o limite de tempo do vídeo, por exemplo numa entrevista ou numa chamada, com o vídeo pausado ou com o sistema aberto. Leva cerca de 3 a 4 minutos. Cada bloco pode ser dito sozinho.

**1. Abertura (≈20 s).** Neste projeto, desenvolvi o Pedacinhos de Maria, um sistema de pedidos criado para modernizar a operação de um restaurante familiar. Ele integra o atendimento ao cliente, a gestão dos pedidos e a cozinha em tempo real, e foi desenhado a partir da rotina real do restaurante, não de um modelo genérico de delivery.

**2. O pedido do cliente (≈35 s).** O cliente abre o cardápio do dia no celular, sem login e sem cadastro, porque cadastro obrigatório faz o cliente desistir. Ele escolhe o prato, o acompanhamento, os extras e a bebida, sempre vendo o total estimado. Depois informa só o que a cozinha precisa: nome, horário de retirada, se vai consumir no local ou levar, um telefone de contato e se quer talher descartável. O aviso por WhatsApp só é usado se ele marcar o consentimento. Antes de enviar, ele revisa o pedido e confirma.

**3. As duas formas de pagamento (≈40 s).** Existem dois caminhos, com regras diferentes. No balcão, o cliente paga na retirada, em dinheiro, PIX presencial, cartão de crédito ou débito; por isso o pedido vai direto para a cozinha e nunca é marcado como pago pelo sistema. No pagamento online, a única opção é o PIX Copia e Cola, exibido na própria tela, sem redirecionar o cliente para outro site. E aqui está a regra mais importante: um pedido online só chega à cozinha depois de uma confirmação de pagamento válida. Assim, a cozinha não prepara comida que não foi paga.

**4. O backend (≈35 s).** O backend é um monólito modular em Java 21 e Spring Boot, com módulos de cardápio, pedidos, pagamentos e autenticação. Ele valida cada regra no servidor: horário de funcionamento, itens ativos, horário de retirada e telefone. Os preços vêm do catálogo e o total é recalculado no servidor, nunca aceito do navegador. O pedido é gravado no MongoDB Atlas com uma chave de idempotência, para que um clique duplo não crie dois pedidos. Os quatro frontends (landing page, aplicativo do cliente, painel da cozinha e administração) são HTML, CSS e JavaScript, sem framework.

**5. A cozinha em tempo real (≈30 s).** Quando um pedido entra, o backend publica o evento por WebSocket com STOMP. A cozinha vê o ticket aparecer na hora, inicia o preparo e depois marca como pronto, e o cliente acompanha cada mudança de status no celular. Como conexões caem, o painel se reconecta sozinho e faz uma ressincronização periódica com o servidor, para que nenhum pedido fique de fora.

**6. A infraestrutura financeira (≈50 s).** No pagamento online, a OpenPix envia um webhook quando o PIX é pago. Esse webhook chega a um API Gateway na AWS, e uma Lambda valida a assinatura RSA-SHA256 da OpenPix. O evento vai para uma fila SQS, com retentativas e uma fila de mensagens mortas (DLQ) para os casos que falham repetidamente. Uma segunda Lambda consome a fila e chama o backend com uma assinatura HMAC própria, com janela de tempo contra replay. O backend não confia só no evento: ele consulta a cobrança na OpenPix, confere valor e referência e confirma o pagamento de forma idempotente. Se o mesmo evento chegar duas vezes, o pedido é liberado uma única vez. Na demonstração, a OpenPix e o WhatsApp são simulados; a homologação com os serviços reais é uma etapa separada, ainda pendente.

**7. Encerramento (≈25 s).** O que guiou as decisões foi o contexto do negócio: segurança, consistência no pagamento e resiliência a falhas, mas com uma experiência simples para o cliente e para a cozinha. Cada regra importante tem testes automatizados no CI, que hoje somam mais de 2.400 testes, e as decisões de arquitetura estão registradas em ADRs no repositório. É uma arquitetura do tamanho do problema: robusta onde o dinheiro está envolvido e simples onde a operação precisa de agilidade.

## Checagem de qualidade das legendas

| Critério | Resultado |
|---|---|
| Idioma | Português brasileiro, narração em primeira pessoa |
| Quantidade | 40 legendas, de 0:00.4 a 3:03.6 |
| Linhas por legenda | No máximo 2; no máximo 46 caracteres por linha |
| Velocidade de leitura | No máximo 18,1 caracteres por segundo (média de 14) |
| Sobreposição | Nenhuma; nenhuma legenda atravessa troca de cena |
| Posição | Faixa opaca de 130 px na base (y ≥ 950). A moldura do celular e a da cozinha terminam em y = 946, então nenhum botão, formulário ou dado fica coberto. |
| Fonte e contraste | Inter Medium 44 px, branca sobre #1d1512 (contraste acima de 15:1). Equivale a cerca de 2,2% da altura da tela, o que continua legível no celular em tela cheia. |
| Sincronia | Verificada quadro a quadro: um quadro extraído do meio de cada uma das 40 legendas mostra a cena descrita |
| Dados pessoais | Nenhum: só os dados fictícios da gravação (nomes "Marina" e "Lucas" e um telefone de teste fictício) |
