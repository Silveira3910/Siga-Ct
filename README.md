# SigaCT

App Android que traça e acompanha rotas a pé dentro do Prédio 07 (Centro de Tecnologia, UFSM). Funciona sem internet: o mapa do prédio vai dentro do app como um grafo em JSON.

Projeto da disciplina UFSM00278 – Projeto Integrador em Engenharia de Computação II.

## O que o app faz

- Busca a sala pelo número da plaquinha ou pelo nome e calcula o menor caminho (A*), inclusive entre andares.
- Opção "Evitar escadas".
- Mostra a planta do andar com a rota, a posição, a direção do celular e a instrução atual; troca o andar sozinho na escada.
- Acompanha a pessoa pelos passos (detector de passos do celular) ou em modo simulação.
- Recalcula a rota quando a pessoa sai do caminho:
  - pelo botão "Saí da rota" (digita a porta mais perto ou toca no mapa) ou "Recalcular daqui";
  - sozinho, com o rastreador por sensores (passos + bússola + barômetro), sem precisar de coleta;
  - opcionalmente pelo Wi-Fi, se a coleta dos sinais for feita na tela "Coleta de Wi-Fi".

## Pastas

```
SigaCT2/                          projeto Android (Kotlin + Jetpack Compose)
  app/src/main/java/SigaCT/siga_ct/
    MainActivity.kt               tela principal, mapa, busca, navegação
    ViewModel.kt                  estado da tela e regras da navegação (NavegacaoViewModel)
    ui/theme/                     cores, tipografia e formas do app
    CarregadorGrafo.kt            lê o JSON do grafo
    Grafos.kt                     nós, arestas, rota (A* / Dijkstra)
    Navegacao.kt                  posição ao longo da rota e instruções
    Planta.kt                     planta de fundo de cada andar
    Rastreador.kt                 filtro de partículas preso ao grafo
    Sensores.kt                   bússola, barômetro e preferências salvas
    Wifi.kt, ImpressoesWifi.kt    leitura e comparação de sinais Wi-Fi
    TelaColeta.kt                 tela de coleta de Wi-Fi
  app/src/main/assets/            grafo JSON (prédio inteiro e por andar) e plantas PNG
.github/workflows/gerar-apk.yml   gera o APK a cada push
*.zip                             versões antigas, enviadas antes do código ir para o repositório
```

## Como rodar

- **Android Studio:** abrir a pasta `SigaCT2` e rodar no celular (Android 8 ou mais novo).
- **Sem Android Studio:** em Actions → última execução de "Gerar APK" → Artifacts → `app-debug`. Baixar, extrair e instalar o APK no celular.

## Equipe

- Estêvão Rigo de Lima
- Jhordan Amilcar Rodrigues Souza
- Marcus Vinicius Durão da Silveira
- Miguel dos Santos Baggio

O relatório final e o histórico de commits mostram o que cada um fez.
