# BaixaTube

App Android feito do zero para baixar vídeos do YouTube em até 4K e áudio em MP3 ou M4A.
Grátis, sem anúncios e sem bibliotecas externas: tudo é Java puro e APIs do próprio Android.

## O que ele faz

- Vídeo em todas as resoluções disponíveis (144p até 2160p/4K, inclusive 60 fps)
- MP3 em 320, 192 ou 128 kbps (codificador MP3 próprio, em Java)
- Áudio M4A original, sem perda de qualidade
- Junta vídeo e áudio automaticamente (o YouTube entrega os dois separados acima de 360p)
- Aparece no menu "Compartilhar" do app do YouTube
- Continua baixando com o app fechado, com progresso na notificação e botão de cancelar
- Salva em `Filmes/BaixaTube` (vídeos) e `Música/BaixaTube` (áudios)

Requer Android 8.0 ou mais novo.

## Como gerar o APK

### Opção 1: pelo GitHub, sem instalar nada (dá para fazer pelo celular)

1. Crie uma conta em github.com e um repositório novo (pode ser privado).
2. Envie todos os arquivos desta pasta para o repositório, mantendo as pastas
   (incluindo a pasta oculta `.github`).
3. Abra a aba **Actions** do repositório. O processo "Gerar APK" roda sozinho (uns 3 a 5 minutos).
4. Quando terminar, clique na execução e baixe **BaixaTube-apk** em "Artifacts".
5. Descompacte o .zip e instale o `.apk` (o Android vai pedir para permitir apps de fontes desconhecidas).

### Opção 2: no computador, com Android Studio

1. Abra esta pasta no Android Studio.
2. Menu **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.
3. O APK fica em `app/build/outputs/apk/`.

## Estrutura

| Arquivo | Função |
|---|---|
| `YouTube.java` | Busca os links dos streams pela API interna do YouTube |
| `DownloadOption.java` | Monta a lista de qualidades (vídeo + áudio certos para cada resolução) |
| `Downloader.java` | Download em partes de 10 MB, com novas tentativas |
| `MediaTools.java` | Junta vídeo + áudio (MediaMuxer) e decodifica o áudio para MP3 |
| `mp3/Mp3Encoder.java` | Codificador MP3 em Java puro, portado do shine (LGPL) |
| `DownloadService.java` | Serviço em segundo plano, notificações e gravação na galeria |
| `MainActivity.java` | Tela do app |

## Se parar de funcionar

O YouTube muda a API interna de tempos em tempos. Quando os downloads falharem com
"HTTP 403" ou "Vídeo indisponível", atualize as versões dos clientes na lista
`CLIENTS` em `YouTube.java` (os valores atuais usados pelo projeto yt-dlp são uma boa referência)
e gere o APK de novo.

## Aviso

Baixar vídeos vai contra os termos de uso do YouTube. Use apenas para conteúdo seu,
livre de direitos ou que você tenha permissão para baixar.

O codificador MP3 é derivado do shine (LGPL 2.0), então este projeto deve permanecer
de código aberto se for distribuído.
