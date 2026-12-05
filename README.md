# ClipMind — Android MVP 0.5.0

Aplicativo Android independente, desenvolvido em Kotlin + Jetpack Compose.

## Funcionalidades implementadas
- Reconhecimento automático de links do YouTube (watch, youtu.be, shorts, embed e live).
- Consulta dos metadados públicos via oEmbed e exibição da miniatura do vídeo.
- Importação do arquivo original por seletor Android.
- Escolha de duração: 1, 5 ou 10 minutos.
- Exportação local do segmento inicial sem reencodificação, usando MediaExtractor + MediaMuxer.\n- Em Android 10 ou superior, publica o MP4 em Filmes/ClipMind, visível na galeria e no gerenciador de arquivos.\n- Notificação de conclusão com o nome e a pasta do arquivo.\n- Geração de uma capa JPEG a partir de um quadro real do vídeo, salva em Imagens/ClipMind.
- Preparação local do modelo Whisper tiny multilíngue quantizado (download inicial aproximado de 104 MB), armazenado no aparelho.
- Runtime sherpa-onnx Android integrado como base da próxima etapa de inferência local.
- Processamento em segundo plano com WorkManager e notificação.
- Sem cadastro, conta externa, chave de API ou assinatura.

## Limitação importante da entrada por link
O link identifica o vídeo e permite mostrar sua prévia, mas não fornece o fluxo de mídia para edição independente. A aplicação não contorna controles do YouTube nem baixa conteúdo por extratores não oficiais. Para processar o vídeo, importe o arquivo original ou outro arquivo que você tenha autorização para utilizar.

## Ainda não implementado
- Execução da transcrição Whisper no áudio do vídeo (próxima etapa de desenvolvimento).
- IA para identificar assuntos e selecionar os melhores trechos.
- Legendas sincronizadas e exportação SRT.
- Reenquadramento vertical com rastreamento de rosto.
- Geração de capas.
- Importação automática de arquivos de fontes que autorizem download direto.

Este MVP ainda não é a versão inteligente completa.

## Compilação
O GitHub Actions compila o APK debug em push para main ou manualmente.

## Saída
O vídeo exportado é salvo em Movies/ClipMind no diretório externo privado do aplicativo.
