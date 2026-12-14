// @ts-check

const path = require('path');
const webpack = require('webpack');
const ForkTsCheckerWebpackPlugin = require('fork-ts-checker-webpack-plugin');
const ESLintPlugin = require('eslint-webpack-plugin');
const { TsconfigPathsPlugin } = require('tsconfig-paths-webpack-plugin');
const packageJson = require('./package.json');

const webpackConfig = (env) => ({
  entry: {
    entrypoint: './src/entrypoint.ts',
    toolview: './src/toolview/index.tsx',
  },
  resolve: {
    extensions: ['.ts', '.tsx', '.js'],
    plugins: [new TsconfigPathsPlugin()],
  },
  // Source maps without eval, so the tool view's content security policy does not need 'unsafe-eval'.
  ...(env.production || !env.development ? { devtool: 'source-map' } : { devtool: 'cheap-module-source-map' }),
  output: {
    path: path.join(__dirname, 'dist'),
    filename: '[name].js',
    publicPath: '/opal/plugins/i2-connect-watch',
  },
  devServer: {
    static: {
      publicPath: '/opal/plugins/i2-connect-watch',
    },
  },
  module: {
    rules: [
      {
        test: /\.tsx?$/,
        loader: 'ts-loader',
        include: [path.join(__dirname, 'src')],
        options: {
          transpileOnly: true,
        },
      },
      {
        test: /\.svg$/,
        type: 'asset/source',
      },
    ],
  },
  plugins: [
    new webpack.DefinePlugin({
      'process.env.PRODUCTION': env.production || !env.development,
      'process.env.NAME': JSON.stringify(packageJson.name),
      'process.env.VERSION': JSON.stringify(packageJson.version),
    }),
    new ForkTsCheckerWebpackPlugin(),
    new ESLintPlugin({ files: './src/**/*.{ts,tsx}' }),
  ],
});

module.exports = webpackConfig;
